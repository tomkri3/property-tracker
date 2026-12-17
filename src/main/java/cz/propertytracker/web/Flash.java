package cz.propertytracker.web;

import cz.propertytracker.watchlist.WatchedListing;
import cz.propertytracker.watchlist.WatchlistService;
import cz.propertytracker.watchlist.WatchlistService.AlreadyWatchedException;
import cz.propertytracker.watchlist.WatchlistService.NotASaleListingException;
import cz.propertytracker.watchlist.WatchlistService.UnrecognizedUrlException;
import cz.propertytracker.watchlist.WatchlistService.WatchlistFullException;

/**
 * A one-time message after a form post (redirect-after-post), with the API status it stands for.
 *
 * @param kind {@code ok}, {@code info}, {@code warn} or {@code error} (the CSS class)
 * @param code what the API would have answered: {@code 201}, {@code 409}, {@code 422 …}, or null
 * @param text the message
 */
public record Flash(String kind, String code, String text) {

  /** Model and flash attribute name. */
  public static final String ATTRIBUTE = "flash";

  public static Flash ok(String text) {
    return new Flash("ok", null, text);
  }

  public static Flash error(String text) {
    return new Flash("error", null, text);
  }

  /**
   * The message for a successful {@code WatchlistService.add} (HTTP 201), by what the immediate
   * detail fetch did ({@link WatchedListing#detailFetch()}).
   */
  public static Flash added(WatchedListing w) {
    String what = w.title() != null ? w.title() : w.url();
    String fetch = w.detailFetch() == null ? "" : w.detailFetch();
    if (fetch.equals("fetched")) {
      return new Flash("ok", "201", "Added to the watchlist: " + what + ". Its page was read now.");
    }
    if (fetch.equals(WatchlistService.BUDGET_EXHAUSTED)) {
      return new Flash(
          "info",
          "201",
          "Stored, not refreshed: "
              + what
              + " is on the watchlist, but its page was not fetched (stored_not_refreshed: daily"
              + " budget of live fetches used up; the daily refresh reads it later).");
    }
    if (fetch.startsWith("skipped: ")) {
      return new Flash(
          "info",
          "201",
          "Stored, not refreshed: "
              + what
              + " is on the watchlist, but its page is not fetched ("
              + fetch.substring("skipped: ".length())
              + ").");
    }
    return new Flash(
        "warn",
        "201",
        "Added to the watchlist: "
            + what
            + ", but its page could not be read now ("
            + fetch
            + "). It is checked again later.");
  }

  /** The message for an exception of {@code WatchlistService.add}; null if it is none of them. */
  public static Flash refused(RuntimeException e) {
    return switch (e) {
      case AlreadyWatchedException a ->
          new Flash("info", "409", "Already on the watchlist (listing " + a.listingId() + ").");
      case WatchlistFullException f ->
          new Flash(
              "error",
              "409 watchlist_full",
              "The watchlist is full ("
                  + f.maxActive()
                  + " listings). Remove one first. Nothing was stored.");
      case NotASaleListingException n ->
          new Flash(
              "error",
              "422 not_a_sale_listing",
              "Not a sale listing: only listings for sale can be watched. Nothing was stored.");
      case UnrecognizedUrlException u ->
          new Flash(
              "error",
              "422 unrecognized_url",
              "Unknown site or not a listing URL: only idnes, bezrealitky, RE/MAX, bazos and"
                  + " sreality listings can be watched ("
                  + u.getMessage()
                  + ").");
      case IllegalArgumentException i -> new Flash("error", "400", i.getMessage());
      default -> null;
    };
  }
}
