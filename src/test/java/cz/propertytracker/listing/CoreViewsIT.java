package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code R__10_core_views.sql}: {@code v_removed_listings} and {@code v_crawl_health}. */
@CrawlIntegrationTest
class CoreViewsIT {

  @Autowired JdbcClient jdbc;

  @BeforeEach
  void clean() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, watchlist, crawl_run restart identity cascade")
        .update();
  }

  long listing(String id, String status, String removedAt) {
    return jdbc.sql(
            """
            insert into listing (source, external_id, url, partition_key, property_type,
              usable_area_m2, location, status, first_seen_at, last_seen_at, removed_at,
              removal_evidence, missing_since)
            values ('v', :id, 'https://example.test/' || :id, 'SALE/FLAT/MSK', 'FLAT', 50,
              ST_SetSRID(ST_MakePoint(18.2625, 49.8209), 4326)::geography, :status,
              '2026-10-01T10:00:00Z', '2026-11-20T10:00:00Z', cast(:removedAt as timestamptz),
              case when :status = 'ACTIVE' then null else 'http_404' end, null)
            returning id
            """)
        .param("id", id)
        .param("status", status)
        .param("removedAt", removedAt)
        .query(Long.class)
        .single();
  }

  void price(long listingId, String at, Long czk) {
    jdbc.sql(
            "insert into listing_price (listing_id, observed_at, price_czk, price_on_request)"
                + " values (:id, cast(:at as timestamptz), :czk, :req)")
        .param("id", listingId)
        .param("at", at)
        .param("czk", czk, java.sql.Types.BIGINT)
        .param("req", czk == null)
        .update();
  }

  @Test
  void removedListingsShowFirstAndLastPriceDiscountAndDaysOnMarket() {
    long removed = listing("r", "REMOVED", "2026-12-01T23:30:00Z");
    price(removed, "2026-10-01T10:00:00Z", 5_000_000L);
    price(removed, "2026-11-01T10:00:00Z", 4_500_000L);
    price(removed, "2026-11-15T10:00:00Z", null);
    long active = listing("a", "ACTIVE", null);
    price(active, "2026-10-01T10:00:00Z", 3_000_000L);

    List<Map<String, Object>> rows =
        jdbc.sql("select * from v_removed_listings").query().listOfRows();

    assertThat(rows).hasSize(1);
    Map<String, Object> r = rows.getFirst();
    assertThat(r.get("listing_id")).isEqualTo(removed);
    assertThat(r.get("first_price_czk")).isEqualTo(5_000_000L);
    assertThat(r.get("last_price_czk")).isEqualTo(4_500_000L);
    assertThat(r.get("discount_czk")).isEqualTo(500_000L);
    assertThat((BigDecimal) r.get("discount_pct")).isEqualByComparingTo("10.0");
    assertThat((BigDecimal) r.get("price_per_m2")).isEqualByComparingTo("90000");
    // 2026-10-01 to 2026-12-01T23:30Z, which is 2026-12-02 00:30 in Prague
    assertThat(r.get("days_on_market")).isEqualTo(62);
    assertThat(r.get("removal_evidence")).isEqualTo("http_404");
    assertThat(r.get("status")).isEqualTo("REMOVED");
    assertThat(r.get("price_points")).isEqualTo(3);
    assertThat(r.get("lat")).isEqualTo(49.8209);
    assertThat(r.get("lon")).isEqualTo(18.2625);
  }

  /** R1 / FIX-B: rows stored before the fix (removed before first seen) never go negative. */
  @Test
  void daysOnMarketIsNeverNegative() {
    listing("early", "REMOVED", "2026-09-01T10:00:00Z"); // first seen 2026-10-01
    assertThat(
            jdbc.sql("select days_on_market from v_removed_listings").query(Integer.class).single())
        .isZero();
    assertThat(jdbc.sql("select days_on_market from v_rpt_listings").query(Integer.class).single())
        .isZero();
  }

  @Test
  void aListingSoldBeforeTrackingKeepsItsRowWithoutRemovalDateAndDays() {
    long id = listing("s", "SOLD_CONFIRMED", "2026-10-01T10:00:00Z");
    jdbc.sql("update listing set sold_before_tracking = true where id = :id")
        .param("id", id)
        .update();
    Map<String, Object> r = jdbc.sql("select * from v_removed_listings").query().singleRow();
    assertThat(r.get("status")).isEqualTo("SOLD_CONFIRMED");
    assertThat(r.get("removed_at")).isNull();
    assertThat(r.get("days_on_market")).isNull();
    assertThat(r.get("sold_before_tracking")).isEqualTo(true);
    Map<String, Object> p =
        jdbc.sql("select removed_at, sold_before_tracking from v_rpt_listing_points")
            .query()
            .singleRow();
    assertThat(p.get("removed_at")).isNull();
    assertThat(p.get("sold_before_tracking")).isEqualTo(true);
  }

  /** FIX-B's sold_before_tracking, then (P2-A, V7) property_id and relisted end the views. */
  @Test
  void soldBeforeTrackingIsTheLastColumnOfTheRemovedAndReportingViews() {
    for (String view : List.of("v_removed_listings", "v_rpt_listings")) {
      List<String> columns =
          jdbc.sql(
                  """
                  select column_name from information_schema.columns
                  where table_schema = current_schema() and table_name = :view
                  order by ordinal_position
                  """)
              .param("view", view)
              .query(String.class)
              .list();
      assertThat(columns.subList(columns.size() - 3, columns.size()))
          .as(view)
          .containsExactly("sold_before_tracking", "property_id", "relisted");
    }
    for (String view : List.of("v_rpt_listing_points")) {
      List<String> columns =
          jdbc.sql(
                  """
                  select column_name from information_schema.columns
                  where table_schema = current_schema() and table_name = :view
                  order by ordinal_position
                  """)
              .param("view", view)
              .query(String.class)
              .list();
      assertThat(columns.getLast()).as(view).isEqualTo("sold_before_tracking");
    }
    List<String> removed =
        jdbc.sql(
                """
                select column_name from information_schema.columns
                where table_schema = current_schema() and table_name = 'v_removed_listings'
                order by ordinal_position
                """)
            .query(String.class)
            .list();
    // §5.4 order, then the FIX-B column, then P2-A's two
    assertThat(removed)
        .containsExactly(
            "listing_id",
            "source",
            "external_id",
            "url",
            "title",
            "property_type",
            "property_subtype",
            "disposition",
            "usable_area_m2",
            "land_area_m2",
            "locality_text",
            "city",
            "district",
            "region",
            "lat",
            "lon",
            "status",
            "removed_at",
            "removal_evidence",
            "last_detail_status",
            "first_seen_at",
            "last_seen_at",
            "missing_since",
            "relist_count",
            "reserved",
            "seller_kind",
            "agency_name",
            "first_price_czk",
            "last_price_czk",
            "last_price_observed_at",
            "discount_czk",
            "discount_pct",
            "price_per_m2",
            "days_on_market",
            "price_points",
            "sold_before_tracking",
            "property_id",
            "relisted");
  }

  @Test
  void crawlHealthShowsTheLastRunAndTheLastCompleteRun() {
    jdbc.sql(
            """
            insert into crawl_run (source, partition, kind, mode, started_at, finished_at, status,
              site_total, seen, new, items_scanned, pages, requests, errors, parse_errors,
              incomplete_reason)
            values
              ('idnes', 'SALE/FLAT/MSK', 'FULL', 'FULL', now() - interval '8 hours',
               now() - interval '8 hours' + interval '5 minutes', 'COMPLETE', 1697, 1690, 12, 1697,
               71, 71, 0, 0, null),
              ('idnes', 'SALE/FLAT/MSK', 'FULL', 'FULL', now() - interval '4 hours',
               now() - interval '4 hours' + interval '5 minutes', 'PARTIAL', 1700, 1500, 3, 1500,
               60, 61, 1, 2, 'fetch-failed: x'),
              ('idnes', null, 'DETAIL', 'FULL', now() - interval '3 hours',
               now() - interval '3 hours', 'COMPLETE', null, 20, 0, 20, 0, 20, 0, 0, null)
            """)
        .update();

    List<Map<String, Object>> rows =
        jdbc.sql("select * from v_crawl_health order by kind").query().listOfRows();

    assertThat(rows).hasSize(2);
    Map<String, Object> detail = rows.get(0);
    assertThat(detail.get("kind")).isEqualTo("DETAIL");
    assertThat(detail.get("partition")).isNull();
    Map<String, Object> full = rows.get(1);
    assertThat(full.get("last_status")).isEqualTo("PARTIAL");
    assertThat(full.get("last_site_total")).isEqualTo(1700);
    assertThat(full.get("last_items_scanned")).isEqualTo(1500);
    assertThat(full.get("last_seen")).isEqualTo(1500);
    assertThat((BigDecimal) full.get("last_coverage_pct")).isEqualByComparingTo("88.2");
    assertThat(full.get("last_errors")).isEqualTo(1);
    assertThat(full.get("last_incomplete_reason")).isEqualTo("fetch-failed: x");
    assertThat(full.get("last_complete_site_total")).isEqualTo(1697);
    assertThat(((BigDecimal) full.get("hours_since_complete")).doubleValue()).isBetween(7.8, 8.0);
    assertThat(full.get("runs_total")).isEqualTo(2);
    assertThat(full.get("runs_24h")).isEqualTo(2);
    assertThat(full.get("partial_24h")).isEqualTo(1);
    assertThat(full.get("errors_24h")).isEqualTo(1);
    assertThat(full.get("parse_errors_24h")).isEqualTo(2);
    assertThat(full.get("requests_24h")).isEqualTo(132);
  }

  @Test
  void viewsSelectOnlyFromTables() {
    List<Map<String, Object>> used =
        jdbc.sql(
                """
                select u.view_name, u.table_name, t.table_type
                from information_schema.view_table_usage u
                join information_schema.tables t
                  on t.table_schema = u.table_schema and t.table_name = u.table_name
                where u.view_name in ('v_removed_listings', 'v_crawl_health')
                """)
            .query()
            .listOfRows();
    assertThat(used).isNotEmpty();
    assertThat(used).allSatisfy(u -> assertThat(u.get("table_type")).isEqualTo("BASE TABLE"));
    String definitions =
        jdbc.sql(
                "select string_agg(definition, ' ') from pg_views where viewname in"
                    + " ('v_removed_listings', 'v_crawl_health')")
            .query(String.class)
            .single();
    assertThat(definitions).doesNotContain("tracker_ro");
    assertThat(OffsetDateTime.now()).isNotNull();
  }
}
