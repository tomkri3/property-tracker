package cz.propertytracker.bargain;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Bargain thresholds ({@code tracker.bargain.*}, environment {@code BARGAIN_*}); {@link
 * BargainProfileSeeder} writes them to {@code bargain_profile}, which {@code v_bargain} reads.
 *
 * @param belowMedianPct a property is a bargain when its price per m² is at least this many percent
 *     below the median of its comparables
 * @param minComparables fewest comparables for a median (town first, then district)
 * @param priceDropPct a property is a bargain when its asking price is at least this many percent
 *     below the highest price it ever asked
 * @param houseMinPriceCzk a house (cottage too) priced below this is no bargain and no comparable
 */
@ConfigurationProperties("tracker.bargain")
public record BargainProperties(
    @DefaultValue("15") BigDecimal belowMedianPct,
    @DefaultValue("5") int minComparables,
    @DefaultValue("5") BigDecimal priceDropPct,
    @DefaultValue("1000000") long houseMinPriceCzk) {

  /** Fails with a message naming the key when a value is out of range. */
  public BargainProperties {
    require(
        belowMedianPct.signum() > 0 && belowMedianPct.compareTo(BigDecimal.valueOf(100)) < 0,
        "BARGAIN_BELOW_MEDIAN_PCT must be above 0 and below 100");
    require(minComparables >= 1, "BARGAIN_MIN_COMPARABLES must be at least 1");
    require(
        priceDropPct.signum() > 0 && priceDropPct.compareTo(BigDecimal.valueOf(100)) < 0,
        "BARGAIN_PRICE_DROP_PCT must be above 0 and below 100");
    require(houseMinPriceCzk >= 0, "BARGAIN_HOUSE_MIN_PRICE_CZK must not be negative");
  }

  private static void require(boolean ok, String message) {
    if (!ok) {
      throw new IllegalArgumentException(message);
    }
  }
}
