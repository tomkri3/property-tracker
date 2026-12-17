package cz.propertytracker.api.admin;

import cz.propertytracker.crawl.CrawlRejectedException;
import cz.propertytracker.crawl.DetailRefetcher;
import cz.propertytracker.crawl.RefetchCandidates;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Selective re-fetch (P2-D), behind {@code ApiTokenFilter} like every {@code /api/**} path.
 *
 * <ul>
 *   <li>{@code POST /api/admin/refetch-details} {@code {"listingIds": [..], "reason": ".."}}: 200
 *       with per-id results and one DETAIL run per source ({@link DetailRefetcher}); at most
 *       {@value DetailRefetcher#MAX_IDS} ids. Sends live requests through the polite client. 400
 *       for no ids, too many, a missing reason or a bad body; 409 while a crawl of one of the
 *       sources runs (nothing is fetched).
 *   <li>{@code GET /api/admin/refetch-candidates?reason=redaction-damage}: 200 with the listing ids
 *       whose stored description looks over-redacted ({@link RefetchCandidates}); no text, no HTTP
 *       request. 400 for an unknown reason.
 * </ul>
 */
@RestController
@RequestMapping("/api/admin")
public class RefetchController {

  /** Body of {@code POST /api/admin/refetch-details}. */
  public record RefetchRequest(List<Long> listingIds, String reason) {}

  /** Answer of {@code GET /api/admin/refetch-candidates}. */
  public record Candidates(String reason, int count, List<Long> listingIds) {}

  private final DetailRefetcher refetcher;
  private final RefetchCandidates candidates;

  public RefetchController(DetailRefetcher refetcher, RefetchCandidates candidates) {
    this.refetcher = refetcher;
    this.candidates = candidates;
  }

  @PostMapping("/refetch-details")
  public DetailRefetcher.Report refetchDetails(@RequestBody(required = false) RefetchRequest body) {
    if (body == null) {
      throw new IllegalArgumentException(
          "a JSON body {\"listingIds\": [..], \"reason\": \"..\"} is required");
    }
    return refetcher.refetch(body.listingIds(), body.reason());
  }

  @GetMapping("/refetch-candidates")
  public Candidates refetchCandidates(@RequestParam String reason) {
    List<Long> ids = candidates.find(reason);
    return new Candidates(RefetchCandidates.REDACTION_DAMAGE, ids.size(), ids);
  }

  @ExceptionHandler(CrawlRejectedException.class)
  ResponseEntity<Map<String, Object>> rejected(CrawlRejectedException e) {
    HttpStatus status =
        e.reason() == CrawlRejectedException.Reason.BUSY
            ? HttpStatus.CONFLICT
            : HttpStatus.BAD_REQUEST;
    return error(status, e.reason().name().toLowerCase(Locale.ROOT), e.getMessage());
  }

  @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
  ResponseEntity<Map<String, Object>> badRequest(Exception e) {
    String message =
        e instanceof HttpMessageNotReadableException
            ? "the body is not valid JSON of the form {\"listingIds\": [..], \"reason\": \"..\"}"
            : e.getMessage();
    return error(HttpStatus.BAD_REQUEST, "bad_request", message);
  }

  private static ResponseEntity<Map<String, Object>> error(
      HttpStatus status, String error, String message) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("status", status.value());
    body.put("error", error);
    body.put("message", message == null ? "" : message);
    return ResponseEntity.status(status).body(body);
  }
}
