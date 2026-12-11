package cz.propertytracker.source;

import java.util.Objects;

/**
 * One crawlable slice of a source, e.g. sale/flats/MSK. Its {@link #key()} is stored as {@code
 * listing.partition_key} and {@code crawl_run.partition}.
 *
 * @param offer offer type, never null
 * @param type property type, never null (a partition is never UNKNOWN)
 * @param region region code, upper case, e.g. {@code "MSK"}
 */
public record Partition(OfferType offer, PropertyType type, String region) {

  public Partition {
    Objects.requireNonNull(offer, "offer");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(region, "region");
    if (type == PropertyType.UNKNOWN) {
      throw new IllegalArgumentException("a partition cannot have property type UNKNOWN");
    }
    if (!region.matches("[A-Z]{2,8}")) {
      throw new IllegalArgumentException("region must be an upper-case code, got: " + region);
    }
  }

  /** The stored form, e.g. {@code "SALE/FLAT/MSK"}. */
  public String key() {
    return offer + "/" + type + "/" + region;
  }

  /** Inverse of {@link #key()}. */
  public static Partition parse(String key) {
    String[] parts = Objects.requireNonNull(key, "key").split("/", -1);
    if (parts.length != 3) {
      throw new IllegalArgumentException("not a partition key: " + key);
    }
    return new Partition(OfferType.valueOf(parts[0]), PropertyType.valueOf(parts[1]), parts[2]);
  }

  @Override
  public String toString() {
    return key();
  }
}
