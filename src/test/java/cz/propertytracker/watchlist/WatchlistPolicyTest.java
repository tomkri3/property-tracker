package cz.propertytracker.watchlist;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** {@link WatchlistPolicy}: which watched listings are fetched on add and by the refresher. */
class WatchlistPolicyTest {

  /** Registered adapters: idnes (enabled), bazos (disabled), sreality (crawl as given). */
  static WatchlistPolicy policy(boolean srealityCrawl, boolean srealityWatchlist) {
    Set<String> enabled = srealityCrawl ? Set.of("idnes", "sreality") : Set.of("idnes");
    Set<String> known = Set.of("idnes", "bazos", "sreality");
    return new WatchlistPolicy(enabled::contains, known::contains, srealityWatchlist);
  }

  @ParameterizedTest(name = "{0} crawl={1} watchlist={2} -> {3}")
  @CsvSource({
    // source, SOURCES_SREALITY_ENABLED, WATCHLIST_SREALITY_ENABLED, fetched on add
    "idnes,    false, false, true",
    "bazos,    false, false, false",
    "bazos,    false, true,  false",
    "sreality, false, false, false",
    "sreality, false, true,  true",
    "sreality, true,  false, true",
    "unknown,  false, true,  false",
  })
  void fetchOnAdd(String source, boolean crawl, boolean watchlist, boolean fetched) {
    WatchlistPolicy p = policy(crawl, watchlist);
    assertThat(p.fetchesOnAdd(source)).isEqualTo(fetched);
    assertThat(p.noFetchReason(source) == null).isEqualTo(fetched);
  }

  @ParameterizedTest(name = "{0} partition={1} crawl={2} watchlist={3} -> {4}")
  @CsvSource(
      nullValues = "-",
      value = {
        // source, partition_key, SOURCES_SREALITY_ENABLED, WATCHLIST_SREALITY_ENABLED, refreshed
        "idnes,    -,             false, false, true", // watchlist-only: no crawl covers it
        "idnes,    SALE/FLAT/MSK, false, false, false", // the idnes crawl covers it
        "bazos,    -,             false, true,  false", // disabled source: no requests at all
        "bazos,    SALE/FLAT/MSK, false, true,  false",
        "sreality, -,             false, false, false", // sreality off for the watchlist
        "sreality, -,             false, true,  true",
        "sreality, SALE/FLAT/MSK, false, true,  true", // its crawl is off, so nothing covers it
        "sreality, SALE/FLAT/MSK, true,  true,  false", // the sreality crawl covers it
        "sreality, -,             true,  false, false", // refreshed only with the watchlist flag
        "unknown,  -,             false, true,  false",
      })
  void refresh(
      String source, String partition, boolean crawl, boolean watchlist, boolean refreshed) {
    assertThat(policy(crawl, watchlist).refreshes(source, partition)).isEqualTo(refreshed);
  }
}
