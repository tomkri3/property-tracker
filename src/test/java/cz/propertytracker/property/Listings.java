package cz.propertytracker.property;

import java.math.BigDecimal;
import java.time.Instant;

/** {@link MatchListing} fixtures for the unit tests (no database). */
final class Listings {

  /** Ostrava, Poruba; about 111 m per 0.001° of latitude. */
  static final double LAT = 49.8209;

  static final double LON = 18.2625;

  static final Instant SEEN = Instant.parse("2026-10-01T10:00:00Z");

  private Listings() {}

  /**
   * An ACTIVE idnes 2+kk flat of 50 m² in Ostrava at {@link #LAT}/{@link #LON} for 5,000,000 Kč,
   * first seen {@link #SEEN}, appearance known.
   */
  static MatchListing.Builder flat(long id) {
    return MatchListing.builder(id)
        .source("idnes")
        .type("FLAT")
        .status("ACTIVE")
        .disposition("2+kk")
        .usableArea(new BigDecimal("50.00"))
        .city("Ostrava")
        .location(LAT, LON)
        .price(5_000_000L, false)
        .firstSeenAt(SEEN);
  }

  /** An ACTIVE idnes house of 120 m² on 600 m² of land in Ostrava for 6,000,000 Kč. */
  static MatchListing.Builder house(long id) {
    return MatchListing.builder(id)
        .source("idnes")
        .type("HOUSE")
        .status("ACTIVE")
        .usableArea(new BigDecimal("120.00"))
        .landArea(new BigDecimal("600.00"))
        .city("Ostrava")
        .location(LAT, LON)
        .price(6_000_000L, false)
        .firstSeenAt(SEEN);
  }

  /** {@code metres} north of {@link #LAT}. */
  static double north(double metres) {
    return LAT + metres / 111_195.0;
  }

  static BigDecimal m2(String value) {
    return new BigDecimal(value);
  }

  static Instant at(String iso) {
    return Instant.parse(iso);
  }
}
