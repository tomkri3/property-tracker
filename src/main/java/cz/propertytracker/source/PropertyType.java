package cz.propertytracker.source;

/**
 * Property type. Stored as {@code listing.property_type}. {@link #UNKNOWN} is allowed for watchlist
 * URLs whose type cannot be told before the detail fetch.
 */
public enum PropertyType {
  FLAT,
  HOUSE,
  /** A building plot or other land (sale only, no building). */
  LAND,
  UNKNOWN
}
