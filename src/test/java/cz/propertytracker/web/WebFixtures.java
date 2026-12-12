package cz.propertytracker.web;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Seeds the web UI test database: properties of the stub views ({@code stub_property}), listings
 * linked to them ({@code listing.property_id}), price history, watchlist rows and relisted marks.
 * Builders start from plausible defaults; {@code set(column, value)} overrides any column.
 */
final class WebFixtures {

  static final Instant T0 = Instant.parse("2026-12-01T09:00:00Z");
  static final Instant T1 = Instant.parse("2026-12-05T09:00:00Z");
  static final Instant T2 = Instant.parse("2026-12-11T09:00:00Z");

  private final JdbcClient jdbc;
  private int externalIds;

  WebFixtures(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  void truncate() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, watchlist, crawl_run,"
                + " watchlist_fetch_budget,"
                + " stub_property, stub_relisted restart identity cascade")
        .update();
  }

  /** A property of {@code v_property} (and of {@code v_interest_properties} unless overridden). */
  Row property(long id) {
    Row r = new Row("stub_property", "property_id");
    r.set("property_id", id)
        .set("property_type", "FLAT")
        .set("disposition", "3+1")
        .set("usable_area_m2", 70)
        .set("city", "Ostrava")
        .set("district", "Ostrava-město")
        .set("lat", 49.835)
        .set("lon", 18.29)
        .set("listing_count", 1)
        .set("active_listing_count", 1)
        .set("sources", new String[] {"idnes"})
        .set("best_price_czk", 5_000_000L)
        .set("max_price_czk", 5_000_000L)
        .set("first_seen_at", T0)
        .set("last_seen_at", T2)
        .set("status", "ACTIVE")
        .set("match_confidence", 1)
        .set("in_interest", true);
    return r;
  }

  /** An ACTIVE idnes flat listing of {@code propertyId} (null = none). */
  Row listing(Long propertyId) {
    String ext = "ext" + (++externalIds);
    Row r = new Row("listing", "id");
    r.set("source", "idnes")
        .set("external_id", ext)
        .set("url", "https://reality.idnes.cz/detail/prodej/byt/ostrava/" + ext + "/")
        .set("partition_key", "SALE/FLAT/MSK")
        .set("property_type", "FLAT")
        .set("title", "Prodej bytu 3+1 70 m²")
        .set("disposition", "3+1")
        .set("usable_area_m2", 70)
        .set("city", "Ostrava")
        .set("district", "Ostrava-město")
        .set("status", "ACTIVE")
        .set("price_czk", 5_000_000L)
        .set("first_seen_at", T0)
        .set("last_seen_at", T2)
        .set("property_id", propertyId);
    return r;
  }

  /** A price observation (on request when {@code price} is null). */
  void price(long listingId, Instant at, Long price) {
    jdbc.sql(
            "insert into listing_price (listing_id, observed_at, price_czk, price_on_request)"
                + " values (:id, :at, :price, :onRequest)")
        .param("id", listingId)
        .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
        .param("price", price, java.sql.Types.BIGINT)
        .param("onRequest", price == null)
        .update();
  }

  void watch(long listingId, String note) {
    jdbc.sql(
            "insert into watchlist (listing_id, added_at, added_via, note, active)"
                + " values (:id, :at, 'api', :note, true)")
        .param("id", listingId)
        .param("at", OffsetDateTime.ofInstant(T1, ZoneOffset.UTC))
        .param("note", note, java.sql.Types.VARCHAR)
        .update();
  }

  void relisted(long listingId) {
    jdbc.sql("insert into stub_relisted (listing_id) values (:id)").param("id", listingId).update();
  }

  /** One row to insert. */
  final class Row {
    private final String table;
    private final String key;
    private final Map<String, Object> values = new LinkedHashMap<>();

    Row(String table, String key) {
      this.table = table;
      this.key = key;
    }

    Row set(String column, Object value) {
      values.put(
          column, value instanceof Instant i ? OffsetDateTime.ofInstant(i, ZoneOffset.UTC) : value);
      return this;
    }

    /** Inserts the row; returns its key. */
    long insert() {
      MapSqlParameterSource p = new MapSqlParameterSource();
      values.forEach((c, v) -> {
        if (v == null) {
          p.addValue(c, null, java.sql.Types.NULL);
        } else {
          p.addValue(c, v);
        }
      });
      String columns = String.join(", ", values.keySet());
      String params =
          values.keySet().stream()
              .map(c -> values.get(c) == null ? "null" : ":" + c)
              .collect(Collectors.joining(", "));
      return jdbc.sql(
              "insert into "
                  + table
                  + " ("
                  + columns
                  + ") values ("
                  + params
                  + ") returning "
                  + key)
          .paramSource(p)
          .query(Long.class)
          .single();
    }
  }
}
