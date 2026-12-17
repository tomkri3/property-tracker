package cz.propertytracker.watchlist;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * One actively watched listing as the API shows it: the {@code v_watchlist} columns (same order,
 * camelCase), its price history, and on {@code POST} what happened to the immediate detail fetch.
 *
 * @param priceHistory every {@code listing_price} row, oldest first
 * @param detailFetch {@code POST} only: {@code fetched}, {@code error: …}, {@code failed: …} or
 *     {@code skipped: …} (no HTTP request was made); null in lists
 */
public record WatchedListing(
    long listingId,
    String source,
    String externalId,
    String url,
    String title,
    String propertyType,
    String propertySubtype,
    String disposition,
    BigDecimal usableAreaM2,
    BigDecimal landAreaM2,
    String localityText,
    String city,
    String district,
    Double lat,
    Double lon,
    Long priceCzk,
    boolean priceOnRequest,
    String priceNote,
    BigDecimal pricePerM2,
    Long firstPriceCzk,
    BigDecimal priceChangePct,
    String topFloor,
    Integer floorNp,
    Integer floorsTotal,
    String status,
    boolean reserved,
    String sellerKind,
    String agencyName,
    Instant firstSeenAt,
    Instant lastSeenAt,
    Instant sourceCreatedAt,
    Integer daysOnMarket,
    List<String> flags,
    Instant removedAt,
    String removalEvidence,
    String lastDetailStatus,
    int pricePoints,
    Instant addedAt,
    String addedVia,
    String note,
    Instant lastCheckedAt,
    List<PricePoint> priceHistory,
    String detailFetch) {

  /**
   * One observed price.
   *
   * @param observedAt when it was first observed
   * @param priceCzk the price, null when on request
   * @param priceOnRequest the listing showed "price on request"
   */
  public record PricePoint(Instant observedAt, Long priceCzk, boolean priceOnRequest) {}

  public WatchedListing {
    flags = flags == null ? List.of() : List.copyOf(flags);
    priceHistory = priceHistory == null ? List.of() : List.copyOf(priceHistory);
  }

  /** A copy with this price history. */
  public WatchedListing withPriceHistory(List<PricePoint> history) {
    return new WatchedListing(
        listingId,
        source,
        externalId,
        url,
        title,
        propertyType,
        propertySubtype,
        disposition,
        usableAreaM2,
        landAreaM2,
        localityText,
        city,
        district,
        lat,
        lon,
        priceCzk,
        priceOnRequest,
        priceNote,
        pricePerM2,
        firstPriceCzk,
        priceChangePct,
        topFloor,
        floorNp,
        floorsTotal,
        status,
        reserved,
        sellerKind,
        agencyName,
        firstSeenAt,
        lastSeenAt,
        sourceCreatedAt,
        daysOnMarket,
        flags,
        removedAt,
        removalEvidence,
        lastDetailStatus,
        pricePoints,
        addedAt,
        addedVia,
        note,
        lastCheckedAt,
        history,
        detailFetch);
  }

  /** A copy with this {@link #detailFetch()} note. */
  public WatchedListing withDetailFetch(String fetch) {
    return new WatchedListing(
        listingId,
        source,
        externalId,
        url,
        title,
        propertyType,
        propertySubtype,
        disposition,
        usableAreaM2,
        landAreaM2,
        localityText,
        city,
        district,
        lat,
        lon,
        priceCzk,
        priceOnRequest,
        priceNote,
        pricePerM2,
        firstPriceCzk,
        priceChangePct,
        topFloor,
        floorNp,
        floorsTotal,
        status,
        reserved,
        sellerKind,
        agencyName,
        firstSeenAt,
        lastSeenAt,
        sourceCreatedAt,
        daysOnMarket,
        flags,
        removedAt,
        removalEvidence,
        lastDetailStatus,
        pricePoints,
        addedAt,
        addedVia,
        note,
        lastCheckedAt,
        priceHistory,
        fetch);
  }
}
