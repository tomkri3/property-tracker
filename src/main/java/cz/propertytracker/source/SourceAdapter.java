package cz.propertytracker.source;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * One listing portal. Implementations are Spring beans in {@code cz.propertytracker.source.<code>}
 * and are always registered, even when the source is disabled: enablement is checked by the
 * runner's {@code SourceRegistry} and {@code HostPolicy}, so {@link #recognize} works for the
 * watchlist while crawling is off.
 *
 * <p>Adapters never persist and never touch the database; they fetch only through {@link
 * CrawlContext#http()} and must not catch {@code SourceBlockedException}.
 */
public interface SourceAdapter {

  /** Stable lower-case code, stored as {@code listing.source}: idnes, bezrealitky, remax, … */
  String code();

  /** Lower-case host names this adapter fetches from, e.g. {@code reality.idnes.cz}. */
  Set<String> hosts();

  /** Partitions this adapter can crawl, e.g. SALE/FLAT/MSK and SALE/HOUSE/MSK. */
  List<Partition> partitions();

  /** Crawl modes this adapter supports; always contains FULL. */
  Set<CrawlMode> modes();

  /**
   * Crawls one partition and streams every in-scope summary into {@code sink}.
   *
   * @return counts for the completeness gate; the runner decides COMPLETE
   */
  CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink);

  /** Fetches one detail page and classifies it. Never returns null. */
  DetailResult fetchDetail(ListingRef ref, CrawlContext ctx);

  /** Pure URL parsing, no I/O: is this a listing URL of this source? */
  Optional<UrlMatch> recognize(URI url);

  /**
   * Re-derives the building features from what a detail stored, without I/O: the stored {@code
   * listing_detail.payload} (this adapter's own {@link ListingDetail#payloadJson()} after central
   * redaction), the listing title and the stored description. Adapters give the same result as
   * their {@link #fetchDetail} did for the same page. Used to reprocess stored details.
   *
   * @param payloadJson the stored payload (a JSON object), or null
   * @return the features, or null if the adapter has no rules of its own (the caller then reads the
   *     text alone)
   */
  default BuildingFeatures buildingFeatures(
      String payloadJson, String title, String descriptionText) {
    return null;
  }
}
