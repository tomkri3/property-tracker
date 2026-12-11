package cz.propertytracker.watchlist;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.crawl.http.HostPolicy;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Which watched listings the watchlist may fetch (docs/PLAN.md §7a). Pure decisions, no I/O.
 *
 * <ul>
 *   <li><b>On add</b> ({@link #fetchesOnAdd}): the detail is fetched right away if the source is
 *       enabled ({@code SOURCES_<CODE>_ENABLED}), or it is sreality and {@code
 *       WATCHLIST_SREALITY_ENABLED=true}. Otherwise the URL is stored with zero HTTP requests.
 *   <li><b>Refresher</b> ({@link #refreshes}): only listings that no enabled crawl covers, i.e. not
 *       ({@code partition_key} set and the source enabled). Of those, sreality only with {@code
 *       WATCHLIST_SREALITY_ENABLED=true}, every other source only while it is enabled (the host
 *       policy refuses the hosts of a disabled source anyway).
 * </ul>
 */
@Component
public class WatchlistPolicy {

  /** Adapter code of sreality. */
  public static final String SREALITY = HostPolicy.SREALITY;

  private final Predicate<String> sourceEnabled;
  private final Predicate<String> adapterExists;
  private final boolean srealityWatchlist;

  @Autowired
  public WatchlistPolicy(SourceRegistry registry, TrackerProperties properties) {
    this(
        registry::isEnabled,
        code -> registry.find(code).isPresent(),
        properties.watchlist() != null && properties.watchlist().srealityEnabled());
  }

  /**
   * @param sourceEnabled {@code tracker.sources.<code>.enabled} of a registered adapter
   * @param adapterExists an adapter with this code is registered
   * @param srealityWatchlist {@code WATCHLIST_SREALITY_ENABLED}
   */
  public WatchlistPolicy(
      Predicate<String> sourceEnabled, Predicate<String> adapterExists, boolean srealityWatchlist) {
    this.sourceEnabled = sourceEnabled;
    this.adapterExists = adapterExists;
    this.srealityWatchlist = srealityWatchlist;
  }

  /** True if adding a listing of {@code source} fetches its detail right away. */
  public boolean fetchesOnAdd(String source) {
    if (!adapterExists.test(source)) {
      return false;
    }
    return sourceEnabled.test(source) || (SREALITY.equals(source) && srealityWatchlist);
  }

  /** Why {@link #fetchesOnAdd} is false, for the API response; null if it is true. */
  public String noFetchReason(String source) {
    if (fetchesOnAdd(source)) {
      return null;
    }
    if (SREALITY.equals(source)) {
      return "sreality is not enabled (WATCHLIST_SREALITY_ENABLED=false)";
    }
    return "source " + source + " is disabled";
  }

  /**
   * True if the refresher fetches a watched listing of {@code source} with this {@code
   * partition_key}: no enabled crawl covers it, and its source may be fetched for the watchlist.
   */
  public boolean refreshes(String source, String partitionKey) {
    if (!adapterExists.test(source)) {
      return false;
    }
    boolean crawled = sourceEnabled.test(source);
    if (crawled && partitionKey != null) {
      return false;
    }
    if (SREALITY.equals(source)) {
      return srealityWatchlist;
    }
    return crawled;
  }
}
