package cz.propertytracker.property;

import java.math.BigDecimal;

/**
 * Why a listing belongs to its property ({@code property_match.rule}), strongest first. The
 * confidence of a match is fixed per rule (and, for {@link #AGENCY_REF}, per variant).
 */
public enum MatchRule {
  /** The listing founded its property: nothing matched, or every candidate was refused. */
  ANCHOR,
  /** Rule 1: the same significant agency reference, same agency or within 300 m. */
  AGENCY_REF,
  /** Rule 2: exact locations within 25 m, same usable area (±3% or ±2 m²). */
  GPS_AREA,
  /** Rule 2 with an approximate location: wider radius, and the price within ±3%. */
  GPS_APPROX_PRICE,
  /** Rule 3, no location: same city, usable area, disposition (and land area for houses). */
  CITY_AREA;

  /** Confidence of an anchor. */
  static final double ANCHOR_CONFIDENCE = 1.0;

  /** Rule 1 when both listings name the same agency. */
  static final double REF_SAME_AGENCY = 0.95;

  /** Rule 1 when the agencies differ (or are unknown) but the locations are close. */
  static final double REF_NEAR = 0.90;

  static final double GPS = 0.85;
  static final double GPS_APPROX = 0.70;

  /** Rule 3 with exactly equal prices. */
  static final double CITY = 0.60;

  /** Rule 3 for houses when a price is unknown. */
  static final double CITY_NO_PRICE = 0.55;

  /** Rule 3 with prices that differ, within the tolerance. */
  static final double CITY_NEAR_PRICE = 0.50;

  /** A confidence as stored ({@code numeric(4,3)}). */
  static BigDecimal stored(double confidence) {
    return BigDecimal.valueOf(confidence).setScale(3, java.math.RoundingMode.HALF_UP);
  }
}
