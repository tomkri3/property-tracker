package cz.propertytracker.web;

import cz.propertytracker.watchlist.WatchedListing;
import cz.propertytracker.watchlist.WatchlistService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The watchlist page ({@code /watchlist}): the {@code v_watchlist} rows with sparklines, add by URL
 * (through {@link WatchlistService}, like {@code POST /api/watchlist}), edit a note, remove. Every
 * form redirects back with a {@link Flash} message.
 */
@Controller
public class WatchlistPageController {

  /**
   * One watched listing.
   *
   * @param propertyId its property, or null
   * @param spark its price sparkline, or null without a price
   */
  public record WatchRow(WatchedListing w, Long propertyId, PriceChart.Sparkline spark) {

    /** The listing URL if it may be linked, else null ({@link Format#safeUrl}). */
    public String safeUrl() {
      return Format.safeUrl(w.url());
    }
  }

  private final WatchlistService watchlist;
  private final WebWatchlistQueries queries;

  public WatchlistPageController(WatchlistService watchlist, WebWatchlistQueries queries) {
    this.watchlist = watchlist;
    this.queries = queries;
  }

  @GetMapping("/watchlist")
  public String list(Model model) {
    List<WatchedListing> watched = watchlist.list();
    Map<Long, Long> properties =
        queries.propertyIds(watched.stream().map(WatchedListing::listingId).toList());
    model.addAttribute(
        "rows",
        watched.stream()
            .map(w ->
                new WatchRow(
                    w,
                    properties.get(w.listingId()),
                    PriceChart.sparkline(w.priceHistory(), sparkEnd(w))))
            .toList());
    return "watchlist";
  }

  @PostMapping("/watchlist")
  public String add(
      @RequestParam(required = false) String url,
      @RequestParam(required = false) String note,
      RedirectAttributes redirect) {
    Flash flash;
    try {
      flash = Flash.added(watchlist.add(url, note, PropertyController.VIA_WEB));
    } catch (RuntimeException e) {
      flash = Flash.refused(e);
      if (flash == null) {
        throw e;
      }
      if (url != null) {
        redirect.addFlashAttribute("lastUrl", url.strip());
      }
    }
    redirect.addFlashAttribute(Flash.ATTRIBUTE, flash);
    return "redirect:/watchlist";
  }

  @PostMapping("/watchlist/{listingId}/note")
  public String note(
      @PathVariable long listingId,
      @RequestParam(required = false) String note,
      RedirectAttributes redirect) {
    Flash flash;
    try {
      flash =
          queries.updateNote(listingId, note)
              ? Flash.ok("Note saved.")
              : Flash.error("That listing is not on the watchlist.");
    } catch (IllegalArgumentException e) {
      flash = Flash.error(e.getMessage());
    }
    redirect.addFlashAttribute(Flash.ATTRIBUTE, flash);
    return "redirect:/watchlist";
  }

  @PostMapping("/watchlist/{listingId}/remove")
  public String remove(@PathVariable long listingId, RedirectAttributes redirect) {
    redirect.addFlashAttribute(
        Flash.ATTRIBUTE,
        watchlist.remove(listingId)
            ? Flash.ok("Removed from the watchlist.")
            : Flash.error("That listing is not on the watchlist."));
    return "redirect:/watchlist";
  }

  /** The sparkline runs to the removal, else to the last check. */
  private static Instant sparkEnd(WatchedListing w) {
    if (w.removedAt() != null && !"ACTIVE".equals(w.status()) && !"MISSING".equals(w.status())) {
      return w.removedAt();
    }
    return w.lastCheckedAt() != null ? w.lastCheckedAt() : w.lastSeenAt();
  }
}
