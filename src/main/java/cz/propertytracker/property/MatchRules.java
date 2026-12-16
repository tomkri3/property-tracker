package cz.propertytracker.property;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The matching rules (docs/PHASE2.md "Matching rules"; thresholds in {@link
 * PropertyMatchingProperties}). Pure and deterministic.
 *
 * <p><b>A match</b> ({@link #match}) between two flats or two houses that are sales, strongest rule
 * first:
 *
 * <ol>
 *   <li>{@link MatchRule#AGENCY_REF}: the same significant agency reference (at least {@code
 *       min-ref-length} letters and digits after dropping leading zeros, so idnes numbers such as
 *       {@code TST-0001} never count), and the same agency ({@link AgencyKeys#agencyKey}) or both
 *       locations within {@code ref-max-distance-m}.
 *   <li>{@link MatchRule#GPS_AREA}: two exact locations within {@code precise-radius-m} (geography
 *       {@code ST_DWithin}, distance supplied by the caller), both usable areas known and within
 *       {@code area-tolerance-pct} or {@code area-tolerance-m2}, the same disposition when both are
 *       known.
 *   <li>{@link MatchRule#GPS_APPROX_PRICE}: as 2, with at least one approximate location (bazos,
 *       sreality) within {@code approximate-radius-m}, and both prices known and within {@code
 *       approximate-price-tolerance-pct}.
 *   <li>{@link MatchRule#CITY_AREA}: at least one listing without a location; the same city, the
 *       same usable area ({@code no-gps-area-tolerance-m2}), not two different known agencies;
 *       flats: both dispositions known and equal, both prices known and within {@code
 *       no-gps-price-tolerance-pct}; houses: the same disposition when both are known, both land
 *       areas known and the same ({@code no-gps-land-tolerance-m2}), the prices within the
 *       tolerance when both are known.
 * </ol>
 *
 * <p><b>A conflict</b> ({@link #conflict}) keeps two listings out of one property, whatever
 * matched: different types (or not a flat/house sale), the same source (unless one was removed or
 * sold before the other appeared, up to {@code relist-grace}, and the later one's appearance is
 * known: a relist), different known dispositions, usable or land areas beyond the tolerance,
 * different known floors, different significant references of the same agency or the same source,
 * exact locations more than {@code max-distance-m} apart (unless the reference is the same),
 * different streets (a title naming "ul. X" against another listing's locality street), different
 * known cities, and, for two active listings, prices more than {@code max-price-difference-pct}
 * apart.
 */
final class MatchRules {

  /** Mean Earth radius (m) for the haversine distance of the conflict and rule-1 checks. */
  private static final double EARTH_RADIUS_M = 6_371_008.8;

  /** Plots: exact locations at most this far apart (m) ... */
  static final double LAND_RADIUS_M = 30;

  /** ... with land areas within this percentage ... */
  static final double LAND_AREA_TOLERANCE_PCT = 1;

  /** ... and prices within this percentage. */
  static final double LAND_PRICE_TOLERANCE_PCT = 5;

  private final PropertyMatchingProperties p;

  MatchRules(PropertyMatchingProperties p) {
    this.p = Objects.requireNonNull(p);
  }

  PropertyMatchingProperties settings() {
    return p;
  }

  /**
   * A match found between two listings.
   *
   * @param distanceM the distance that decided (rules 1-2), else null
   * @param evidence the values compared, for {@code property_match.evidence}
   */
  record Match(
      MatchRule rule,
      double confidence,
      long partnerId,
      Double distanceM,
      Map<String, Object> evidence) {}

  /**
   * The strongest rule that matches {@code a} to {@code b}, or empty. Conflicts are not checked
   * here ({@link #conflict}).
   *
   * @param gpsDistanceM the geography distance of the two locations if they are within the radius
   *     that applies to them (rule 2 candidates from {@code ST_DWithin}), else null
   */
  Optional<Match> match(MatchListing a, MatchListing b, Double gpsDistanceM) {
    if (a.id == b.id || !a.matchable() || !b.matchable() || !a.type.equals(b.type)) {
      return Optional.empty();
    }
    String ref = a.significantRef(p.minRefLength());
    if (ref != null && ref.equals(b.significantRef(p.minRefLength()))) {
      boolean sameAgency = a.agencyKey != null && a.agencyKey.equals(b.agencyKey);
      Double d = gpsDistanceM != null ? gpsDistanceM : distance(a, b);
      boolean near = d != null && d <= p.refMaxDistanceM();
      if (sameAgency || near) {
        Map<String, Object> e = evidence(b);
        e.put("agency_ref", ref);
        e.put("same_agency", sameAgency);
        if (sameAgency) {
          e.put("agency", a.agencyKey);
        }
        putDistance(e, d);
        return Optional.of(
            new Match(
                MatchRule.AGENCY_REF,
                sameAgency ? MatchRule.REF_SAME_AGENCY : MatchRule.REF_NEAR,
                b.id,
                d,
                e));
      }
    }
    if (a.soldBeforeTracking || b.soldBeforeTracking) {
      return Optional.empty(); // a card sold before tracking carries no usable price or floor
    }
    if ("LAND".equals(a.type)) {
      return matchPlot(a, b, gpsDistanceM);
    }
    boolean areas = areaClose(a.usableArea, b.usableArea);
    boolean dispositions = sameOrUnknown(a.dispKey, b.dispKey);
    if (gpsDistanceM != null && areas && dispositions) {
      boolean approx = a.approximateLocation || b.approximateLocation;
      if (!approx && gpsDistanceM <= p.preciseRadiusM() && floorOrPriceKnown(a, b)) {
        Map<String, Object> e = sizeEvidence(a, b);
        putDistance(e, gpsDistanceM);
        return Optional.of(new Match(MatchRule.GPS_AREA, MatchRule.GPS, b.id, gpsDistanceM, e));
      }
      if (approx
          && gpsDistanceM <= p.approximateRadiusM()
          && pricesWithin(a.priceCzk, b.priceCzk, p.approximatePriceTolerancePct())) {
        Map<String, Object> e = sizeEvidence(a, b);
        putDistance(e, gpsDistanceM);
        e.put("approximate_location", true);
        putPrices(e, a, b);
        return Optional.of(
            new Match(MatchRule.GPS_APPROX_PRICE, MatchRule.GPS_APPROX, b.id, gpsDistanceM, e));
      }
    }
    double city = cityConfidence(a, b);
    if (city > 0) {
      Map<String, Object> e = sizeEvidence(a, b);
      e.put("city", a.cityKey);
      putPrices(e, a, b);
      return Optional.of(new Match(MatchRule.CITY_AREA, city, b.id, null, e));
    }
    return Optional.empty();
  }

  /**
   * Plots (after the agency reference rule): only two exact locations within {@link
   * #LAND_RADIUS_M}, both land areas known and within {@link #LAND_AREA_TOLERANCE_PCT}, both prices
   * known and within {@link #LAND_PRICE_TOLERANCE_PCT}. Never by city alone (a developer's plots
   * are the same size and price) and never by an approximate location.
   */
  private Optional<Match> matchPlot(MatchListing a, MatchListing b, Double gpsDistanceM) {
    if (gpsDistanceM == null
        || !a.preciseLocation()
        || !b.preciseLocation()
        || gpsDistanceM > LAND_RADIUS_M
        || a.landArea == null
        || b.landArea == null
        || a.landArea.signum() <= 0
        || b.landArea.signum() <= 0
        || Math.abs(a.landArea.doubleValue() - b.landArea.doubleValue())
            > LAND_AREA_TOLERANCE_PCT
                    / 100.0
                    * Math.max(a.landArea.doubleValue(), b.landArea.doubleValue())
                + 1e-9
        || !pricesWithin(a.priceCzk, b.priceCzk, LAND_PRICE_TOLERANCE_PCT)) {
      return Optional.empty();
    }
    Map<String, Object> e = evidence(b);
    e.put("land_area_m2", pair(a.landArea, b.landArea));
    putDistance(e, gpsDistanceM);
    putPrices(e, a, b);
    return Optional.of(new Match(MatchRule.GPS_AREA, MatchRule.GPS, b.id, gpsDistanceM, e));
  }

  /**
   * Exact locations of two flats whose floor is unknown on either side: a position in a panel
   * estate fits many equal flats, so both prices must be known and close, or the agency the same.
   */
  private boolean floorOrPriceKnown(MatchListing a, MatchListing b) {
    if (!"FLAT".equals(a.type) || (a.floorNp != null && b.floorNp != null)) {
      return true;
    }
    return (a.agencyKey != null && a.agencyKey.equals(b.agencyKey))
        || pricesWithin(a.priceCzk, b.priceCzk, p.gpsAreaPriceTolerancePct());
  }

  /**
   * Rule 3: the confidence (0.60 equal prices, 0.50 within the tolerance, 0.55 a house with an
   * unknown price), or 0 if the pair does not match.
   */
  private double cityConfidence(MatchListing a, MatchListing b) {
    if (a.hasLocation() && b.hasLocation()) {
      return 0;
    }
    if (a.cityKey == null || !a.cityKey.equals(b.cityKey)) {
      return 0;
    }
    if (a.agencyKey != null && b.agencyKey != null && !a.agencyKey.equals(b.agencyKey)) {
      return 0;
    }
    if (!within(a.usableArea, b.usableArea, p.noGpsAreaToleranceM2())) {
      return 0;
    }
    boolean prices = a.priceCzk != null && b.priceCzk != null;
    if (prices && !pricesWithin(a.priceCzk, b.priceCzk, p.noGpsPriceTolerancePct())) {
      return 0;
    }
    if ("FLAT".equals(a.type)) {
      if (a.dispKey == null || !a.dispKey.equals(b.dispKey) || !prices) {
        return 0;
      }
    } else if (!sameOrUnknown(a.dispKey, b.dispKey)
        || !within(a.landArea, b.landArea, p.noGpsLandToleranceM2())) {
      return 0;
    }
    if (!prices) {
      return MatchRule.CITY_NO_PRICE;
    }
    return a.priceCzk.equals(b.priceCzk) ? MatchRule.CITY : MatchRule.CITY_NEAR_PRICE;
  }

  /**
   * Why {@code a} and {@code b} can never share a property, or null if nothing speaks against it.
   * Symmetric.
   *
   * @param checkPrice also compare the prices (both listings active)
   */
  String conflict(MatchListing a, MatchListing b, boolean checkPrice) {
    if (!a.matchable() || !b.matchable() || !a.type.equals(b.type)) {
      return "type";
    }
    if (a.source.equals(b.source) && !relistShaped(a, b)) {
      return "same_source";
    }
    String refA = a.significantRef(p.minRefLength());
    String refB = b.significantRef(p.minRefLength());
    boolean sameRef = refA != null && refA.equals(refB);
    // the same agency naming the same reference is the same flat, whatever a portal text parsed
    boolean sameRefAndAgency = sameRef && a.agencyKey != null && a.agencyKey.equals(b.agencyKey);
    if (!sameRefAndAgency) {
      if (AgencyKeys.streetsDiffer(a.titleStreet, b.localityStreet)
          || AgencyKeys.streetsDiffer(b.titleStreet, a.localityStreet)) {
        return "street";
      }
      if (a.dispKey != null && b.dispKey != null && !a.dispKey.equals(b.dispKey)) {
        return "disposition";
      }
      if (a.usableArea != null && b.usableArea != null && !areaClose(a.usableArea, b.usableArea)) {
        return "area";
      }
      if (a.landArea != null && b.landArea != null && !areaClose(a.landArea, b.landArea)) {
        return "land";
      }
    }
    if (a.floorNp != null && b.floorNp != null && !a.floorNp.equals(b.floorNp)) {
      return "floor";
    }
    if (refA != null
        && refB != null
        && !sameRef
        && (a.source.equals(b.source)
            || (a.agencyKey != null && a.agencyKey.equals(b.agencyKey)))) {
      return "agency_ref";
    }
    if (!sameRef && a.preciseLocation() && b.preciseLocation()) {
      Double d = distance(a, b);
      if (d != null && d > p.maxDistanceM()) {
        return "distance";
      }
    }
    if (a.cityKey != null && b.cityKey != null && !a.cityKey.equals(b.cityKey)) {
      return "city";
    }
    if (checkPrice
        && a.priceCzk != null
        && b.priceCzk != null
        && !pricesWithin(a.priceCzk, b.priceCzk, p.maxPriceDifferencePct())) {
      return "price";
    }
    return null;
  }

  /**
   * Two listings of one source may share a property only as a relist: the earlier one is gone
   * (REMOVED or SOLD_CONFIRMED) and the later one appeared after its removal (or at most {@code
   * relist-grace} before it).
   */
  boolean relistShaped(MatchListing a, MatchListing b) {
    MatchListing earlier = earlier(a, b);
    MatchListing later = earlier == a ? b : a;
    if (!earlier.gone() || !later.appearanceKnown) {
      return false;
    }
    Instant from = earlier.removedAt.minus(p.relistGrace());
    return !later.appearedAt().isBefore(from) && later.appearedAt().isAfter(earlier.appearedAt());
  }

  /** The listing that appeared first (ties: the lower id). */
  static MatchListing earlier(MatchListing a, MatchListing b) {
    int c = a.appearedAt().compareTo(b.appearedAt());
    if (c != 0) {
      return c < 0 ? a : b;
    }
    return a.id <= b.id ? a : b;
  }

  boolean areaClose(BigDecimal x, BigDecimal y) {
    if (x == null || y == null) {
      return false;
    }
    double a = x.doubleValue();
    double b = y.doubleValue();
    double tol = Math.max(p.areaToleranceM2(), p.areaTolerancePct() / 100.0 * Math.max(a, b));
    return Math.abs(a - b) <= tol + 1e-9;
  }

  private static boolean within(BigDecimal x, BigDecimal y, double tolerance) {
    return x != null
        && y != null
        && Math.abs(x.doubleValue() - y.doubleValue()) <= tolerance + 1e-9;
  }

  static boolean pricesWithin(Long x, Long y, double pct) {
    if (x == null || y == null) {
      return false;
    }
    long hi = Math.max(x, y);
    return Math.abs(x - y) <= pct / 100.0 * hi + 1e-9;
  }

  private static boolean sameOrUnknown(String x, String y) {
    return x == null || y == null || x.equals(y);
  }

  /** Haversine distance in metres, or null if either has no location. */
  static Double distance(MatchListing a, MatchListing b) {
    if (!a.hasLocation() || !b.hasLocation()) {
      return null;
    }
    double p1 = Math.toRadians(a.lat);
    double p2 = Math.toRadians(b.lat);
    double dp = p2 - p1;
    double dl = Math.toRadians(b.lon - a.lon);
    double h =
        Math.sin(dp / 2) * Math.sin(dp / 2)
            + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
    return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
  }

  private static Map<String, Object> evidence(MatchListing partner) {
    Map<String, Object> e = new LinkedHashMap<>();
    e.put("matched_listing_id", partner.id);
    e.put("matched_source", partner.source);
    return e;
  }

  private static Map<String, Object> sizeEvidence(MatchListing a, MatchListing b) {
    Map<String, Object> e = evidence(b);
    e.put("usable_area_m2", pair(a.usableArea, b.usableArea));
    if (a.landArea != null || b.landArea != null) {
      e.put("land_area_m2", pair(a.landArea, b.landArea));
    }
    if (a.disposition != null || b.disposition != null) {
      e.put("disposition", pair(a.disposition, b.disposition));
    }
    return e;
  }

  private static void putPrices(Map<String, Object> e, MatchListing a, MatchListing b) {
    if (a.priceCzk != null || b.priceCzk != null) {
      e.put("price_czk", pair(a.priceCzk, b.priceCzk));
    }
  }

  private static void putDistance(Map<String, Object> e, Double d) {
    if (d != null) {
      e.put("distance_m", BigDecimal.valueOf(d).setScale(1, RoundingMode.HALF_UP));
    }
  }

  /** [this listing's value, the matched listing's value]. */
  private static java.util.List<Object> pair(Object x, Object y) {
    java.util.List<Object> l = new java.util.ArrayList<>(2);
    l.add(x);
    l.add(y);
    return l;
  }
}
