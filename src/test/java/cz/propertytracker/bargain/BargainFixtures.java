package cz.propertytracker.bargain;

import cz.propertytracker.watchlist.TestListings;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Synthetic properties for the bargain, inbox and web tests: each call inserts a listing (through
 * {@link TestListings}) and a property of its own, so {@code v_property} has one row per call.
 */
public final class BargainFixtures {

  /** A seeded property and its listing. */
  public record Seeded(long propertyId, long listingId) {}

  private final JdbcClient jdbc;
  private final TestListings db;
  private int counter;

  public BargainFixtures(JdbcClient jdbc, TestListings db) {
    this.jdbc = jdbc;
    this.db = db;
  }

  /** A top-floor flat of 50 m² (the interest filter takes it up to 7,000,000 Kč). */
  public Seeded flat(String city, String district, String disposition, long priceCzk) {
    return flat(city, district, disposition, priceCzk, 50);
  }

  public Seeded flat(String city, String district, String disposition, long priceCzk, int area) {
    return seed(
        "flat-" + (++counter),
        "city",
        city,
        "district",
        district,
        "disposition",
        disposition,
        "price_czk",
        priceCzk,
        "usable_area_m2",
        area);
  }

  /** A house of 100 m² (usable area). */
  public Seeded house(String city, String district, long priceCzk) {
    return seed(
        "house-" + (++counter),
        "property_type",
        "HOUSE",
        "partition_key",
        "SALE/HOUSE/MSK",
        "title",
        "Prodej domu 100 m²",
        "disposition",
        null,
        "usable_area_m2",
        100,
        "land_area_m2",
        500,
        "city",
        city,
        "district",
        district,
        "price_czk",
        priceCzk,
        "top_floor",
        null,
        "top_floor_evidence",
        null,
        "floor_np",
        null,
        "floors_total",
        null);
  }

  /** A building plot (property_subtype stavebni) of {@code area} m2 of land. */
  public Seeded plot(String city, String district, long priceCzk, int area) {
    return plot(city, district, priceCzk, area, "stavebni");
  }

  /** A plot of this kind ("stavebni", "ostatni" or null = unknown). */
  public Seeded plot(String city, String district, long priceCzk, int area, String subtype) {
    return seed(
        "plot-" + (++counter),
        "property_type",
        "LAND",
        "partition_key",
        "SALE/LAND/MSK",
        "property_subtype",
        subtype,
        "title",
        "Prodej pozemku " + area + " m²",
        "disposition",
        null,
        "usable_area_m2",
        null,
        "land_area_m2",
        area,
        "city",
        city,
        "district",
        district,
        "price_czk",
        priceCzk,
        "top_floor",
        "UNKNOWN",
        "top_floor_evidence",
        null,
        "floor_np",
        null,
        "floors_total",
        null);
  }

  /** Several flats of one kind: prices in CZK. */
  public List<Seeded> flats(String city, String district, String disposition, long... prices) {
    List<Seeded> out = new ArrayList<>();
    for (long price : prices) {
      out.add(flat(city, district, disposition, price));
    }
    return out;
  }

  /** A listing with these overrides and a property of its own. */
  public Seeded seed(String externalId, Object... overrides) {
    long listing = db.listing(externalId, withLastSeen(overrides));
    long property =
        jdbc.sql("insert into property default values returning id").query(Long.class).single();
    jdbc.sql("update listing set property_id = :p where id = :id")
        .param("p", property)
        .param("id", listing)
        .update();
    return new Seeded(property, listing);
  }

  /** Another listing of an existing property. */
  public long addListing(long propertyId, String externalId, Object... overrides) {
    long listing = db.listing(externalId, withLastSeen(overrides));
    jdbc.sql("update listing set property_id = :p where id = :id")
        .param("p", propertyId)
        .param("id", listing)
        .update();
    return listing;
  }

  /** A late last-seen time first, so a test can set any first-seen time before it. */
  private static Object[] withLastSeen(Object[] overrides) {
    Object[] all = new Object[overrides.length + 2];
    all[0] = "last_seen_at";
    all[1] = "2026-12-11T10:00:00Z";
    System.arraycopy(overrides, 0, all, 2, overrides.length);
    return all;
  }

  /** Empties the tables and the properties; the interest profile is 7 M Kč, top floor only. */
  public void reset() {
    db.truncate();
    jdbc.sql("delete from property").update();
    db.profiles(7_000_000L, "{}", "{}", true, true);
    counter = 0;
  }
}
