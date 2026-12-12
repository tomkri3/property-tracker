package cz.propertytracker.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The "New" inbox ({@code /new}) and the redirect that marks a property seen when its listing is
 * opened ({@code /go/{listingId}}). A property leaves the inbox when "Seen" is pressed, when one of
 * its listing links is opened, or with "Mark all seen"; it comes back when it gets another listing
 * ({@link InboxQueries}).
 */
@Controller
public class InboxController {

  /** Most ids "Mark all seen" accepts (the page shows at most {@link InboxQueries#MAX_ROWS}). */
  private static final int MAX_IDS = InboxQueries.MAX_ROWS * 2;

  private final InboxQueries queries;
  private final BargainQueries bargains;

  public InboxController(InboxQueries queries, BargainQueries bargains) {
    this.queries = queries;
    this.bargains = bargains;
  }

  @GetMapping("/new")
  public String inbox(
      @RequestParam(defaultValue = "interest") String scope,
      HttpServletResponse response,
      Model model) {
    boolean all = "all".equals(scope);
    List<InboxQueries.Row> rows = queries.inbox(all);
    model.addAttribute("all", all);
    model.addAttribute("rows", rows);
    model.addAttribute("total", queries.count(all));
    model.addAttribute("shown", rows.size());
    model.addAttribute("asOf", Instant.now().toEpochMilli());
    model.addAttribute(
        "bargains",
        bargains.byProperty(rows.stream().map(r -> r.property().propertyId()).toList()));
    model.addAttribute("propertyIds", rows.stream().map(r -> r.property().propertyId()).toList());
    response.setHeader("Cache-Control", "no-store");
    return "new";
  }

  /** "Seen" on one row: htmx removes the row and updates the badge; without htmx a redirect. */
  @PostMapping("/new/{propertyId}/seen")
  public String seen(
      @PathVariable long propertyId,
      @RequestParam(required = false) Long asOf,
      @RequestParam(defaultValue = "interest") String scope,
      HttpServletRequest request,
      Model model) {
    queries.markProperty(propertyId, instant(asOf));
    if (Htmx.partial(request)) {
      model.addAttribute("count", queries.unseenCount());
      return "fragments :: newBadgeOob";
    }
    return "redirect:/new" + ("all".equals(scope) ? "?scope=all" : "");
  }

  /** "Mark all seen": the properties the page showed ({@code id}), as of when it was drawn. */
  @PostMapping("/new/seen-all")
  public String seenAll(
      @RequestParam(name = "id", required = false) List<Long> ids,
      @RequestParam(required = false) Long asOf,
      @RequestParam(defaultValue = "interest") String scope,
      RedirectAttributes redirect) {
    List<Long> wanted = ids == null ? List.of() : ids.stream().limit(MAX_IDS).toList();
    int marked = queries.markProperties(wanted, instant(asOf));
    redirect.addFlashAttribute(
        Flash.ATTRIBUTE,
        Flash.ok(
            wanted.isEmpty()
                ? "Nothing to mark."
                : "Marked " + wanted.size() + " properties (" + marked + " listings) as seen."));
    return "redirect:/new" + ("all".equals(scope) ? "?scope=all" : "");
  }

  /**
   * Marks the listing's property seen and redirects to the listing URL stored for that id: never a
   * URL from the request, and only http(s).
   */
  @GetMapping("/go/{listingId}")
  public ResponseEntity<Void> go(@PathVariable long listingId) {
    InboxQueries.Target target =
        queries
            .target(listingId)
            .orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no such listing"));
    String url = Format.safeUrl(target.url());
    if (url == null) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no such listing");
    }
    if (target.propertyId() != null) {
      queries.markProperty(target.propertyId(), null);
    } else {
      queries.markListing(listingId);
    }
    return ResponseEntity.status(HttpStatus.FOUND)
        .header(HttpHeaders.LOCATION, URI.create(url).toASCIIString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .build();
  }

  private static Instant instant(Long epochMillis) {
    return epochMillis == null || epochMillis < 0 ? null : Instant.ofEpochMilli(epochMillis);
  }
}
