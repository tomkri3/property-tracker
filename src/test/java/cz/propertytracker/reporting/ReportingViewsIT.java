package cz.propertytracker.reporting;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.watchlist.TestListings;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@code R__50_reporting.sql} (P2-MB): {@code v_rpt_property_pairs} shows every pair of listings of
 * one property side by side with the property_match row that links them directly, and {@code
 * v_rpt_relists} a relisted removal with both prices and the days in between. Properties and
 * matches are seeded straight into the tables (no matcher), so the matching thresholds do not
 * matter here.
 */
@CrawlIntegrationTest
class ReportingViewsIT {

  @Autowired JdbcClient jdbc;
  TestListings db;

  @BeforeEach
  void clean() {
    db = new TestListings(jdbc);
    db.truncate();
    jdbc.sql("delete from property").update();
  }

  /** A property holding the listings; returns its id. */
  long property(long... listingIds) {
    long id =
        jdbc.sql("insert into property default values returning id").query(Long.class).single();
    for (long listingId : listingIds) {
      jdbc.sql("update listing set property_id = :p where id = :l")
          .param("p", id)
          .param("l", listingId)
          .update();
    }
    return id;
  }

  void match(long listingId, long propertyId, String rule, String confidence, String evidence) {
    jdbc.sql(
            """
            insert into property_match
              (listing_id, property_id, rule, confidence, evidence, matched_at, input_hash)
            values (:l, :p, :rule, cast(:c as numeric), cast(:e as jsonb), now(), 'test')
            """)
        .param("l", listingId)
        .param("p", propertyId)
        .param("rule", rule)
        .param("c", confidence)
        .param("e", evidence)
        .update();
  }

  static String matched(long listingId, String more) {
    return "{\"matched_listing_id\": " + listingId + more + "}";
  }

  @Test
  void aTripleGivesThreePairsTwoOfThemLinkedDirectly() {
    long idnes = db.listing("i1", "source", "idnes", "price_czk", 3_000_000L);
    long bazos =
        db.listing(
            "z1",
            "source",
            "bazos",
            "price_czk",
            3_030_000L,
            "usable_area_m2",
            50.4,
            "lat",
            null,
            "lon",
            null);
    long remax = db.listing("r1", "source", "remax", "price_czk", 3_000_000L);
    long p = property(idnes, bazos, remax);
    match(idnes, p, "ANCHOR", "1.0", "{}");
    match(bazos, p, "CITY_AREA", "0.6", matched(idnes, ", \"matched_source\": \"idnes\""));
    match(remax, p, "AGENCY_REF", "0.95", matched(idnes, ", \"distance_m\": 12.5"));
    long alone = db.listing("a1", "source", "idnes", "city", "Opava");
    match(alone, property(alone), "ANCHOR", "1.0", "{}");

    List<Map<String, Object>> rows =
        jdbc.sql("select * from v_rpt_property_pairs order by site_pair").query().listOfRows();

    assertThat(rows)
        .extracting(r -> r.get("site_pair"))
        .containsExactly("bazos + idnes", "bazos + remax", "idnes + remax");
    Map<String, Object> bazosIdnes = rows.get(0);
    assertThat(bazosIdnes)
        .containsEntry("property_id", p)
        .containsEntry("property_type", "FLAT")
        .containsEntry("source_a", "bazos")
        .containsEntry("source_b", "idnes")
        .containsEntry("listing_id_a", bazos)
        .containsEntry("listing_id_b", idnes)
        .containsEntry("same_source", false)
        .containsEntry("direct", true)
        .containsEntry("rule", "CITY_AREA")
        .containsEntry("price_czk_a", 3_030_000L)
        .containsEntry("price_czk_b", 3_000_000L)
        .containsEntry("url_a", "https://example.test/z1")
        .containsEntry("distance_m", null);
    assertThat((BigDecimal) bazosIdnes.get("confidence")).isEqualByComparingTo("0.6");
    assertThat((BigDecimal) bazosIdnes.get("price_diff_pct")).isEqualByComparingTo("1.0");
    assertThat((BigDecimal) bazosIdnes.get("area_diff_m2")).isEqualByComparingTo("0.4");
    // bazos and RE/MAX both joined through the idnes listing: a pair without a direct link
    assertThat(rows.get(1))
        .containsEntry("listing_id_a", bazos)
        .containsEntry("listing_id_b", remax)
        .containsEntry("direct", false)
        .containsEntry("rule", null)
        .containsEntry("confidence", null);
    Map<String, Object> idnesRemax = rows.get(2);
    assertThat(idnesRemax)
        .containsEntry("listing_id_a", idnes)
        .containsEntry("listing_id_b", remax)
        .containsEntry("direct", true)
        .containsEntry("rule", "AGENCY_REF");
    assertThat((BigDecimal) idnesRemax.get("distance_m")).isEqualByComparingTo("12.5");
    assertThat((BigDecimal) idnesRemax.get("price_diff_pct")).isEqualByComparingTo("0");
  }

  @Test
  void aRelistShowsBothPricesAndTheDaysBetween() {
    long removed =
        db.listing(
            "i2",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-01T10:00:00Z",
            "removal_evidence",
            "absent_2_runs",
            "last_seen_at",
            "2026-11-30T10:00:00Z",
            "price_czk",
            2_900_000L);
    db.price(removed, "2026-10-01T10:00:00Z", 3_000_000L);
    db.price(removed, "2026-11-15T10:00:00Z", 2_900_000L);
    long relist =
        db.listing(
            "i3",
            "source",
            "idnes",
            "first_seen_at",
            "2026-12-06T10:00:00Z",
            "last_seen_at",
            "2026-12-10T10:00:00Z",
            "price_czk",
            2_750_000L);
    db.price(relist, "2026-12-06T10:00:00Z", 2_800_000L);
    db.price(relist, "2026-12-10T10:00:00Z", 2_750_000L);
    jdbc.sql(
            "update listing set relisted_at = cast('2026-12-06T10:00:00Z' as timestamptz),"
                + " relisted_as_listing_id = :n where id = :r")
        .param("n", relist)
        .param("r", removed)
        .update();
    long p = property(removed, relist);
    match(removed, p, "ANCHOR", "1.0", "{}");
    match(relist, p, "GPS_AREA", "0.85", matched(removed, ", \"distance_m\": 0.0"));
    // a removal nobody relisted is no row
    long gone =
        db.listing(
            "i4",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-01T10:00:00Z",
            "city",
            "Opava");
    match(gone, property(gone), "ANCHOR", "1.0", "{}");

    Map<String, Object> row = jdbc.sql("select * from v_rpt_relists").query().singleRow();

    assertThat(row)
        .containsEntry("property_id", p)
        .containsEntry("removed_listing_id", removed)
        .containsEntry("removed_source", "idnes")
        .containsEntry("removed_status", "REMOVED")
        .containsEntry("removal_evidence", "absent_2_runs")
        .containsEntry("relist_listing_id", relist)
        .containsEntry("relist_source", "idnes")
        .containsEntry("relist_status", "ACTIVE")
        .containsEntry("price_at_removal_czk", 2_900_000L)
        .containsEntry("relist_first_price_czk", 2_800_000L)
        .containsEntry("relist_price_czk", 2_750_000L)
        .containsEntry("days_to_relist", 5);
    assertThat(row.get("removed_at")).isNotNull();
    assertThat((BigDecimal) row.get("price_change_pct")).isEqualByComparingTo("-3.4");
    // the relist and its removal are also a pair of the property, on one site
    assertThat(jdbc.sql("select * from v_rpt_property_pairs").query().singleRow())
        .containsEntry("site_pair", "idnes + idnes")
        .containsEntry("same_source", true)
        .containsEntry("direct", true)
        .containsEntry("rule", "GPS_AREA");
  }
}
