package cz.propertytracker.source;

/**
 * Who sells. {@code null} in a summary means "not observed" and never overwrites a stored value;
 * {@link #UNKNOWN} means "observed but undecidable".
 */
public enum SellerKind {
  AGENCY,
  PRIVATE,
  UNKNOWN
}
