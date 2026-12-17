package cz.propertytracker.web;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * One property: the frozen {@code v_property} / {@code v_interest_properties} columns (PHASE2.md),
 * plus values the web UI derives.
 *
 * @param pricePerM2 {@code best_price_czk / usable_area_m2} (plots: land_area_m2), rounded; null
 *     without both
 * @param peakPriceCzk the highest price any of its listings ever asked ({@code listing_price})
 * @param dropPct how far {@code best_price_czk} is below {@code peakPriceCzk}, in % (positive), or
 *     null when it is not below
 * @param links per source the best listing to open (active first, cheapest first); filled for list
 *     pages
 */
public record PropertyRow(
    long propertyId,
    String propertyType,
    String disposition,
    BigDecimal usableAreaM2,
    BigDecimal landAreaM2,
    String city,
    String district,
    Double lat,
    Double lon,
    Integer listingCount,
    Integer activeListingCount,
    List<String> sources,
    Long bestPriceCzk,
    Long maxPriceCzk,
    boolean priceOnRequest,
    Instant firstSeenAt,
    Instant lastSeenAt,
    String status,
    String topFloor,
    List<String> heating,
    String insulation,
    String reconstructed,
    Integer reconstructionYear,
    String energyClass,
    String matchConfidence,
    boolean relisted,
    BigDecimal pricePerM2,
    Long peakPriceCzk,
    BigDecimal dropPct,
    List<SourceLink> links) {

  /**
   * A listing of the property to open on its site.
   *
   * @param source source code
   * @param url the listing URL (only http(s) URLs are ever linked)
   * @param status the listing's status
   */
  public record SourceLink(String source, String url, String status) {

    /** {@link #url()} if it may be linked, else null ({@link Format#safeUrl}). */
    public String safeUrl() {
      return Format.safeUrl(url);
    }
  }

  public PropertyRow {
    sources = sources == null ? List.of() : List.copyOf(sources);
    heating = heating == null ? List.of() : List.copyOf(heating);
    links = links == null ? List.of() : List.copyOf(links);
  }

  /** A copy with these links. */
  public PropertyRow withLinks(List<SourceLink> newLinks) {
    return new PropertyRow(
        propertyId,
        propertyType,
        disposition,
        usableAreaM2,
        landAreaM2,
        city,
        district,
        lat,
        lon,
        listingCount,
        activeListingCount,
        sources,
        bestPriceCzk,
        maxPriceCzk,
        priceOnRequest,
        firstSeenAt,
        lastSeenAt,
        status,
        topFloor,
        heating,
        insulation,
        reconstructed,
        reconstructionYear,
        energyClass,
        matchConfidence,
        relisted,
        pricePerM2,
        peakPriceCzk,
        dropPct,
        newLinks);
  }

  /** True for a flat. */
  public boolean flat() {
    return "FLAT".equals(propertyType);
  }

  /** True for a building plot (land). */
  public boolean plot() {
    return "LAND".equals(propertyType);
  }

  /** True when the location is known (the map is shown). */
  public boolean located() {
    return lat != null && lon != null;
  }
}
