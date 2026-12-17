package cz.propertytracker.api.watchlist;

import cz.propertytracker.watchlist.WatchedListing;
import cz.propertytracker.watchlist.WatchlistService;
import cz.propertytracker.watchlist.WatchlistService.AlreadyWatchedException;
import cz.propertytracker.watchlist.WatchlistService.NotASaleListingException;
import cz.propertytracker.watchlist.WatchlistService.UnrecognizedUrlException;
import cz.propertytracker.watchlist.WatchlistService.WatchlistFullException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * The watchlist API (docs/PLAN.md §7a), behind {@code ApiTokenFilter} like every {@code /api/**}
 * path ({@code Authorization: Bearer $TRACKER_API_TOKEN}).
 *
 * <ul>
 *   <li>{@code POST /api/watchlist} {@code {"url": "…", "note": "…", "addedVia": "claude-session"}}
 *       ({@code note} and {@code addedVia} optional, {@code addedVia} defaults to {@code api}): 201
 *       with the listing after the immediate detail fetch ({@code detailFetch} says what happened)
 *       and {@code Location: /api/watchlist/{listingId}}; 409 if already watched; 422 if no
 *       supported site recognises the URL, or if it is not a sale listing (a rental: error {@code
 *       not_a_sale_listing}, nothing stored; FIX-B); 409 {@code watchlist_full} when {@code
 *       tracker.watchlist.max-active} listings are watched; 400 for a missing URL or a bad body.
 *       Past {@code tracker.watchlist.max-fetches-per-day} live fetches a day the entry is stored
 *       and {@code detailFetch} is {@code stored_not_refreshed: daily budget}. The note is redacted
 *       (e-mail, phone, names).
 *   <li>{@code GET /api/watchlist}: the watched listings, newest first, with current price, status,
 *       flags and price history.
 *   <li>{@code GET /api/watchlist/{listingId}}: one watched listing; 404 if not watched.
 *   <li>{@code DELETE /api/watchlist/{listingId}}: stop watching ({@code active = false}); 204, or
 *       404 if it was not watched.
 * </ul>
 */
@RestController
@RequestMapping("/api/watchlist")
public class WatchlistController {

  /**
   * Body of {@code POST /api/watchlist}.
   *
   * @param url a listing URL of a supported site (idnes, bezrealitky, RE/MAX, bazos, sreality)
   * @param note free text, at most 2000 characters
   * @param addedVia lower-case slug for {@code watchlist.added_via}; default {@code api}
   */
  public record AddRequest(String url, String note, String addedVia) {}

  private final WatchlistService service;

  public WatchlistController(WatchlistService service) {
    this.service = service;
  }

  @PostMapping
  public ResponseEntity<WatchedListing> add(@RequestBody(required = false) AddRequest body) {
    if (body == null) {
      throw new IllegalArgumentException("a JSON body {\"url\": \"…\"} is required");
    }
    WatchedListing added = service.add(body.url(), body.note(), body.addedVia());
    return ResponseEntity.created(URI.create("/api/watchlist/" + added.listingId())).body(added);
  }

  @GetMapping
  public List<WatchedListing> list() {
    return service.list();
  }

  @GetMapping("/{listingId}")
  public ResponseEntity<WatchedListing> get(@PathVariable long listingId) {
    return service
        .get(listingId)
        .map(ResponseEntity::ok)
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  @DeleteMapping("/{listingId}")
  public ResponseEntity<Void> remove(@PathVariable long listingId) {
    return service.remove(listingId)
        ? ResponseEntity.noContent().build()
        : ResponseEntity.notFound().build();
  }

  @ExceptionHandler(NotASaleListingException.class)
  ResponseEntity<Map<String, Object>> notASale(NotASaleListingException e) {
    return error(HttpStatus.UNPROCESSABLE_CONTENT, "not_a_sale_listing", e.getMessage(), null);
  }

  @ExceptionHandler(UnrecognizedUrlException.class)
  ResponseEntity<Map<String, Object>> unrecognized(UnrecognizedUrlException e) {
    return error(HttpStatus.UNPROCESSABLE_CONTENT, "unrecognized_url", e.getMessage(), null);
  }

  @ExceptionHandler(WatchlistFullException.class)
  ResponseEntity<Map<String, Object>> full(WatchlistFullException e) {
    return error(HttpStatus.CONFLICT, "watchlist_full", e.getMessage(), null);
  }

  @ExceptionHandler(AlreadyWatchedException.class)
  ResponseEntity<Map<String, Object>> alreadyWatched(AlreadyWatchedException e) {
    return error(HttpStatus.CONFLICT, "already_watched", e.getMessage(), e.listingId());
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    HttpMessageNotReadableException.class,
    MethodArgumentTypeMismatchException.class
  })
  ResponseEntity<Map<String, Object>> badRequest(Exception e) {
    String message =
        e instanceof HttpMessageNotReadableException
            ? "the body is not valid JSON"
            : e.getMessage();
    return error(HttpStatus.BAD_REQUEST, "bad_request", message, null);
  }

  private static ResponseEntity<Map<String, Object>> error(
      HttpStatus status, String error, String message, Long listingId) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("status", status.value());
    body.put("error", error);
    body.put("message", message == null ? "" : message);
    if (listingId != null) {
      body.put("listingId", listingId);
    }
    return ResponseEntity.status(status).body(body);
  }
}
