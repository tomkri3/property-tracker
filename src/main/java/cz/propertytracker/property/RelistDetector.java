package cz.propertytracker.property;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Relists (pure). A REMOVED or SOLD_CONFIRMED listing R of a property is relisted by another
 * listing N of the same property that appeared later than R and no earlier than {@code
 * relist-grace} before R's removal and no later than {@code relist-window} (60 days) after it:
 * {@code R.removed_at - grace <= N.appeared <= R.removed_at + window}, where "appeared" is the
 * earlier of the first sighting and the portal's listing date. The earliest such N wins (then the
 * lowest id); R gets {@code relisted_at = N.appeared} and {@code relisted_as_listing_id = N}. Every
 * other listing has neither. A SOLD_CONFIRMED listing keeps its status and is flagged the same way.
 * N must have a known appearance ({@link MatchListing#appearanceKnown}): a listing found by its
 * source's first crawl was already on the market, so it relists nothing.
 */
final class RelistDetector {

  /** The relist of one listing; both null when it is not relisted. */
  record Relist(Instant relistedAt, Long relistedAsListingId) {
    static final Relist NONE = new Relist(null, null);
  }

  private final Duration window;
  private final Duration grace;

  RelistDetector(Duration window, Duration grace) {
    this.window = window;
    this.grace = grace;
  }

  /** The relist of every listing of the given properties (listing id to relist). */
  Map<Long, Relist> detect(Collection<List<MatchListing>> properties) {
    Map<Long, Relist> out = new HashMap<>();
    for (List<MatchListing> members : properties) {
      for (MatchListing r : members) {
        out.put(r.id, relist(r, members));
      }
    }
    return out;
  }

  Relist relist(MatchListing r, List<MatchListing> members) {
    if (!r.gone()) {
      return Relist.NONE;
    }
    Instant from = r.removedAt.minus(grace);
    Instant to = r.removedAt.plus(window);
    return members.stream()
        .filter(n -> n.id != r.id && n.appearanceKnown)
        .filter(n -> n.appearedAt().isAfter(r.appearedAt()))
        .filter(n -> !n.appearedAt().isBefore(from) && !n.appearedAt().isAfter(to))
        .min(Comparator.comparing(MatchListing::appearedAt).thenComparingLong(n -> n.id))
        .map(n -> new Relist(n.appearedAt(), n.id))
        .orElse(Relist.NONE);
  }
}
