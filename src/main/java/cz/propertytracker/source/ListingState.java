package cz.propertytracker.source;

/**
 * The state a source shows for a listing it still lists. {@link #RESERVED} maps to {@code
 * listing.reserved = true} (status stays ACTIVE); {@link #SOLD} maps to status SOLD_CONFIRMED.
 */
public enum ListingState {
  ACTIVE,
  RESERVED,
  SOLD
}
