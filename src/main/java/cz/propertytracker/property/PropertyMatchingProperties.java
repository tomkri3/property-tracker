package cz.propertytracker.property;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the property matcher ({@code tracker.property.*}); every value has a default here, so
 * {@code application.yml} needs no entry. The rules are documented on {@link MatchRules}.
 *
 * @param matchAfterCrawl rebuild the properties when a crawl finishes and no other run is active
 * @param matchAfterWatchlistAdd … and after a URL was added to the watchlist (and after a watchlist
 *     refresh)
 * @param minRefLength rule 1: shortest significant agency reference (upper-case letters and digits,
 *     leading zeros dropped); idnes numbers such as {@code TST-0001} stay below it
 * @param refMaxDistanceM rule 1: two equal references of different agencies match only this close
 * @param preciseRadiusM rule 2: largest distance of two exact locations (geography {@code
 *     ST_DWithin})
 * @param approximateRadiusM rule 2 for an approximate location: largest distance
 * @param approximateGpsSources sources whose location is approximate (municipality or post code)
 * @param areaTolerancePct rules 1 and 2 and the conflict check: usable (and land) areas may differ
 *     by this percentage of the larger one …
 * @param areaToleranceM2 … or by this many m², whichever is more
 * @param approximatePriceTolerancePct rule 2 with an approximate location: largest price difference
 *     (percent of the higher price)
 * @param noGpsAreaToleranceM2 rule 3: "the same usable area"
 * @param noGpsLandToleranceM2 rule 3: "the same land area" (houses)
 * @param noGpsPriceTolerancePct rule 3: largest price difference (percent; flats need both prices)
 * @param maxPriceDifferencePct conflict: two active listings whose prices differ by more than this
 *     never share a property
 * @param maxDistanceM conflict: two exact locations farther apart than this never share a property,
 *     unless they have the same significant agency reference
 * @param relistWindow relist: the later listing appeared at most this long after the removal
 * @param relistGrace relist: … or at most this long before it (the removal is detected late: one
 *     crawl later at best), and a same-source pair may overlap this long
 * @param initialCrawlPeriod a listing first seen within this period after its source's earliest
 *     listing (the first crawl of the source), without an earlier portal date, was already on the
 *     market when tracking began: its appearance is unknown, so it never counts as a relist
 * @param gpsAreaPriceTolerancePct rule 2 (exact locations): flats with an unknown floor on either
 *     side need both prices within this percentage, or the same agency
 * @param rebuildLockTimeout a rebuild waits at most this long for a row lock held by a crawl, then
 *     gives way (rolls back) and tries again
 * @param rebuildRetries how many more times a rebuild that gave way (lock timeout, deadlock) runs
 * @param rebuildRetryBackoff pause before the first retry; doubled each time
 */
@ConfigurationProperties("tracker.property")
public record PropertyMatchingProperties(
    @DefaultValue("true") boolean matchAfterCrawl,
    @DefaultValue("true") boolean matchAfterWatchlistAdd,
    @DefaultValue("5") int minRefLength,
    @DefaultValue("300") double refMaxDistanceM,
    @DefaultValue("25") double preciseRadiusM,
    @DefaultValue("3000") double approximateRadiusM,
    @DefaultValue({"bazos", "sreality"}) List<String> approximateGpsSources,
    @DefaultValue("3") double areaTolerancePct,
    @DefaultValue("2") double areaToleranceM2,
    @DefaultValue("3") double approximatePriceTolerancePct,
    @DefaultValue("0.5") double noGpsAreaToleranceM2,
    @DefaultValue("0.5") double noGpsLandToleranceM2,
    @DefaultValue("2") double noGpsPriceTolerancePct,
    @DefaultValue("25") double maxPriceDifferencePct,
    @DefaultValue("1000") double maxDistanceM,
    @DefaultValue("60d") Duration relistWindow,
    @DefaultValue("3d") Duration relistGrace,
    @DefaultValue("1d") Duration initialCrawlPeriod,
    @DefaultValue("3") double gpsAreaPriceTolerancePct,
    @DefaultValue("500ms") Duration rebuildLockTimeout,
    @DefaultValue("4") int rebuildRetries,
    @DefaultValue("1s") Duration rebuildRetryBackoff) {

  public PropertyMatchingProperties {
    approximateGpsSources =
        approximateGpsSources == null
            ? List.of()
            : approximateGpsSources.stream()
                .map(s -> s.strip().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .sorted()
                .distinct()
                .toList();
    require(minRefLength >= 1, "min-ref-length must be >= 1");
    require(refMaxDistanceM >= 0, "ref-max-distance-m must be >= 0");
    require(preciseRadiusM > 0, "precise-radius-m must be > 0");
    require(approximateRadiusM >= preciseRadiusM, "approximate-radius-m must be >= precise");
    require(areaTolerancePct >= 0 && areaToleranceM2 >= 0, "area tolerances must be >= 0");
    require(approximatePriceTolerancePct >= 0, "approximate-price-tolerance-pct must be >= 0");
    require(
        noGpsAreaToleranceM2 >= 0 && noGpsLandToleranceM2 >= 0 && noGpsPriceTolerancePct >= 0,
        "no-gps tolerances must be >= 0");
    require(maxPriceDifferencePct > 0, "max-price-difference-pct must be > 0");
    require(maxDistanceM > 0, "max-distance-m must be > 0");
    require(
        relistWindow != null && !relistWindow.isNegative() && !relistWindow.isZero(),
        "relist-window must be > 0");
    require(relistGrace != null && !relistGrace.isNegative(), "relist-grace must be >= 0");
    require(
        initialCrawlPeriod != null && !initialCrawlPeriod.isNegative(),
        "initial-crawl-period must be >= 0");
    require(gpsAreaPriceTolerancePct >= 0, "gps-area-price-tolerance-pct must be >= 0");
    require(
        rebuildLockTimeout != null
            && !rebuildLockTimeout.isNegative()
            && !rebuildLockTimeout.isZero(),
        "rebuild-lock-timeout must be > 0");
    require(rebuildRetries >= 0, "rebuild-retries must be >= 0");
    require(
        rebuildRetryBackoff != null && !rebuildRetryBackoff.isNegative(),
        "rebuild-retry-backoff must be >= 0");
  }

  /** The defaults (for tests). */
  public static PropertyMatchingProperties defaults() {
    return new PropertyMatchingProperties(
        true,
        true,
        5,
        300,
        25,
        3000,
        List.of("bazos", "sreality"),
        3,
        2,
        3,
        0.5,
        0.5,
        2,
        25,
        1000,
        Duration.ofDays(60),
        Duration.ofDays(3),
        Duration.ofDays(1),
        3,
        Duration.ofMillis(500),
        4,
        Duration.ofSeconds(1));
  }

  /** True if {@code source} gives approximate locations only. */
  public boolean approximate(String source) {
    return source != null && approximateGpsSources.contains(source.toLowerCase(Locale.ROOT));
  }

  /**
   * Every value that changes a match, as one string: part of each listing's input hash, so a
   * changed setting marks every listing for re-matching.
   */
  String fingerprint() {
    return String.join(
        ";",
        "v2",
        String.valueOf(minRefLength),
        String.valueOf(refMaxDistanceM),
        String.valueOf(preciseRadiusM),
        String.valueOf(approximateRadiusM),
        String.join(",", approximateGpsSources),
        String.valueOf(areaTolerancePct),
        String.valueOf(areaToleranceM2),
        String.valueOf(approximatePriceTolerancePct),
        String.valueOf(noGpsAreaToleranceM2),
        String.valueOf(noGpsLandToleranceM2),
        String.valueOf(noGpsPriceTolerancePct),
        String.valueOf(maxPriceDifferencePct),
        String.valueOf(maxDistanceM),
        relistWindow.toString(),
        relistGrace.toString(),
        initialCrawlPeriod.toString(),
        String.valueOf(gpsAreaPriceTolerancePct));
  }

  private static void require(boolean ok, String message) {
    if (!ok) {
      throw new IllegalArgumentException("tracker.property." + message);
    }
  }
}
