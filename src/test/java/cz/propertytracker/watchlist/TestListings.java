package cz.propertytracker.watchlist;

import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Inserts {@code listing}, {@code listing_price}, {@code watchlist} and {@code interest_profile}
 * rows straight into the database for view and refresher tests.
 *
 * <p>{@link #listing} starts from an ACTIVE 2+kk top-floor flat in Ostrava-město for 5,000,000 Kč
 * (50 m², source {@code v}, partition SALE/FLAT/MSK, first seen 2026-10-01) and applies the
 * overrides, given as column/value pairs; a null value clears the column. Columns ending in {@code
 * _at} or {@code _since} take ISO strings. {@code lat}/{@code lon} set the location.
 */
public final class TestListings {

  private final JdbcClient jdbc;

  public TestListings(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Empties every table the lifecycle and the watchlist write. */
  public void truncate() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, watchlist, crawl_run,"
                + " watchlist_fetch_budget"
                + " restart identity cascade")
        .update();
  }

  /**
   * Uses up today's budget of watchlist fetches (also the days around it, whatever the zone and the
   * fixed test clock).
   */
  public void exhaustFetchBudget() {
    jdbc.sql(
            "insert into watchlist_fetch_budget (day, fetches)"
                + " select d::date, 1000 from generate_series(current_date - 366, current_date + 366,"
                + " interval '1 day') d on conflict (day) do update set fetches = 1000")
        .update();
  }

  /** Puts {@code n} extra listings on the watchlist (actively). */
  public void fillWatchlist(int n) {
    for (int i = 0; i < n; i++) {
      watch(listing("filler-" + i), true, null);
    }
  }

  /** Inserts a listing; returns its id. */
  public long listing(String externalId, Object... overrides) {
    Map<String, Object> c = new LinkedHashMap<>();
    c.put("source", "v");
    c.put("external_id", externalId);
    c.put("url", "https://example.test/" + externalId);
    c.put("partition_key", "SALE/FLAT/MSK");
    c.put("property_type", "FLAT");
    c.put("title", "Prodej bytu 2+kk 50 m²");
    c.put("disposition", "2+kk");
    c.put("usable_area_m2", 50);
    c.put("district", "Ostrava-město");
    c.put("city", "Ostrava");
    c.put("price_czk", 5_000_000L);
    c.put("price_on_request", false);
    c.put("top_floor", "YES");
    c.put("top_floor_evidence", "fields");
    c.put("floor_np", 5);
    c.put("floors_total", 5);
    c.put("status", "ACTIVE");
    c.put("first_seen_at", "2026-10-01T10:00:00Z");
    c.put("last_seen_at", "2026-12-01T10:00:00Z");
    c.put("lat", 49.8209);
    c.put("lon", 18.2625);
    if (overrides.length % 2 != 0) {
      throw new IllegalArgumentException("overrides come in column/value pairs");
    }
    for (int i = 0; i < overrides.length; i += 2) {
      c.put((String) overrides[i], overrides[i + 1]);
    }
    Object lat = c.remove("lat");
    Object lon = c.remove("lon");
    MapSqlParameterSource p = new MapSqlParameterSource();
    c.forEach(p::addValue);
    p.addValue("lat", lat, Types.DOUBLE);
    p.addValue("lon", lon, Types.DOUBLE);
    String columns = String.join(", ", c.keySet()) + ", location";
    String values =
        c.keySet().stream()
                .map(k ->
                    k.endsWith("_at") || k.endsWith("_since")
                        ? "cast(:" + k + " as timestamptz)"
                        : ":" + k)
                .collect(Collectors.joining(", "))
            + ", case when cast(:lon as double precision) is null then null"
            + " else ST_SetSRID(ST_MakePoint(:lon, :lat), 4326)::geography end";
    return jdbc.sql("insert into listing (" + columns + ") values (" + values + ") returning id")
        .paramSource(p)
        .query(Long.class)
        .single();
  }

  /** Adds a {@code listing_price} row (null = price on request). */
  public void price(long listingId, String observedAt, Long czk) {
    jdbc.sql(
            "insert into listing_price (listing_id, observed_at, price_czk, price_on_request)"
                + " values (:id, cast(:at as timestamptz), :czk, :req)")
        .param("id", listingId)
        .param("at", observedAt)
        .param("czk", czk, Types.BIGINT)
        .param("req", czk == null)
        .update();
  }

  /** Adds a watchlist row. */
  public void watch(long listingId, boolean active, String note) {
    jdbc.sql(
            "insert into watchlist (listing_id, added_at, added_via, note, active)"
                + " values (:id, '2026-12-05T09:00:00Z', 'claude-session', :note, :active)")
        .param("id", listingId)
        .param("note", note, Types.VARCHAR)
        .param("active", active)
        .update();
  }

  /**
   * Writes the interest profiles: the FLAT row as given, the HOUSE and LAND rows with the same
   * price limit and districts and no other limits.
   */
  public void profiles(
      Long maxPrice,
      String dispositions,
      String districts,
      boolean topFloorOnly,
      boolean includeUnknownFloor) {
    jdbc.sql("delete from interest_profile").update();
    for (String type : new String[] {"FLAT", "HOUSE", "LAND"}) {
      boolean flat = type.equals("FLAT");
      jdbc.sql(
              """
              insert into interest_profile (property_type, max_price_czk, dispositions, districts,
                top_floor_only, include_unknown_floor)
              values (:type, :max, cast(:dispositions as text[]), cast(:districts as text[]),
                :top, :unknown)
              """)
          .param("type", type)
          .param("max", maxPrice, Types.BIGINT)
          .param("dispositions", flat ? dispositions : "{}")
          .param("districts", districts)
          .param("top", flat && topFloorOnly)
          .param("unknown", !flat || includeUnknownFloor)
          .update();
    }
  }

  /** Sets one column of a profile. */
  public void profileValue(String type, String column, Object value) {
    jdbc.sql("update interest_profile set " + column + " = :v where property_type = :type")
        .param("v", value)
        .param("type", type)
        .update();
  }
}
