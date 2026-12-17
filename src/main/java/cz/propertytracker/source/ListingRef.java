package cz.propertytracker.source;

import java.util.Objects;

/**
 * A stored listing handed to {@link SourceAdapter#fetchDetail}.
 *
 * @param listingId {@code listing.id}
 * @param externalId {@code listing.external_id}
 * @param url {@code listing.url} (the last known canonical URL)
 * @param type {@code listing.property_type}; may be UNKNOWN for watchlist-only listings
 */
public record ListingRef(long listingId, String externalId, String url, PropertyType type) {

  public ListingRef {
    Objects.requireNonNull(externalId, "externalId");
    Objects.requireNonNull(url, "url");
    Objects.requireNonNull(type, "type");
  }
}
