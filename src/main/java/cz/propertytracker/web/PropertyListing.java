package cz.propertytracker.web;

import java.time.Instant;

/**
 * One listing of a property ({@code listing} row with {@code property_id}), for the property page.
 *
 * @param watched an active {@code watchlist} row exists
 */
public record PropertyListing(
    long listingId,
    String source,
    String externalId,
    String url,
    String title,
    String status,
    Long priceCzk,
    boolean priceOnRequest,
    Instant firstSeenAt,
    Instant lastSeenAt,
    Instant removedAt,
    String removalEvidence,
    boolean reserved,
    boolean soldBeforeTracking,
    Integer floorNp,
    Integer floorsTotal,
    String topFloor,
    String localityText,
    String agencyName,
    int relistCount,
    boolean watched) {

  /** {@link #url()} if it may be linked, else null ({@link Format#safeUrl}). */
  public String safeUrl() {
    return Format.safeUrl(url);
  }

  /** ACTIVE or MISSING: still (probably) on the market. */
  public boolean onMarket() {
    return "ACTIVE".equals(status) || "MISSING".equals(status);
  }

  /** When its price line ends on the chart: removal if removed, else the last sighting. */
  public Instant chartEnd() {
    return removedAt != null && !onMarket() ? removedAt : lastSeenAt;
  }
}
