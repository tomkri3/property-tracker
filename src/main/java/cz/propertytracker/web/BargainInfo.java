package cz.propertytracker.web;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One row of {@code v_bargain} (R__70): why a property is a bargain.
 *
 * @param discountPct how far its price per m² is below the median of its comparables, in %
 * @param comparableCount the comparables the median is made of
 * @param scope {@code town} or {@code district}: where the comparables come from
 * @param dropPct how far its asking price is below the highest price it ever asked, in %
 * @param dropSince when the first lower price after that peak was observed
 * @param score the larger of the two percentages that count (the sort key)
 */
public record BargainInfo(
    long propertyId,
    boolean belowMedian,
    BigDecimal discountPct,
    Integer comparableCount,
    String scope,
    Long pricePerM2,
    Long medianPricePerM2,
    boolean priceDrop,
    BigDecimal dropPct,
    Long peakPriceCzk,
    Instant dropSince,
    String kind,
    BigDecimal score,
    boolean inInterest) {

  /** The badge text: "bargain −23 % vs median", "price cut −8 %" or both. */
  public String label() {
    StringBuilder b = new StringBuilder();
    if (belowMedian) {
      b.append("bargain −").append(plain(discountPct)).append(" % vs median");
    }
    if (priceDrop) {
      b.append(b.isEmpty() ? "" : " · ").append("price cut −").append(plain(dropPct)).append(" %");
    }
    return b.toString();
  }

  /** The explanation shown under the badge (comparables, peak price). */
  public String detail() {
    StringBuilder b = new StringBuilder();
    if (belowMedian) {
      b.append("median ")
          .append(Format.czkText(medianPricePerM2 == null ? 0 : medianPricePerM2))
          .append("/m² of ")
          .append(comparableCount)
          .append(" comparable")
          .append(comparableCount != null && comparableCount == 1 ? "" : "s")
          .append(" in the same ")
          .append("district".equals(scope) ? "district" : "town");
    }
    if (priceDrop) {
      b.append(b.isEmpty() ? "" : "; ")
          .append("asked up to ")
          .append(Format.czkText(peakPriceCzk == null ? 0 : peakPriceCzk));
      if (dropSince != null) {
        b.append(", lowered ").append(Format.dateText(dropSince));
      }
    }
    return b.toString();
  }

  private static String plain(BigDecimal v) {
    return v == null ? "?" : v.stripTrailingZeros().toPlainString();
  }
}
