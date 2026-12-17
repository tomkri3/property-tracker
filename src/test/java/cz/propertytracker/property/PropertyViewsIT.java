package cz.propertytracker.property;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.interest.FrozenViewColumns;
import cz.propertytracker.interest.InterestProfileSeeder;
import cz.propertytracker.watchlist.TestListings;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@code R__60_property.sql}: the frozen columns of {@code v_property} (docs/PHASE2.md) and {@code
 * v_interest_properties}, their merged values, status and interest filter; and the property columns
 * appended to the listing views.
 */
@CrawlIntegrationTest
class PropertyViewsIT {

  /** docs/PHASE2.md, "Frozen interface between A and C/D: view v_property", in order. */
  static final List<String> FROZEN =
      List.of(
          "property_id bigint",
          "property_type text",
          "disposition text",
          "usable_area_m2 numeric",
          "land_area_m2 numeric",
          "city text",
          "district text",
          "lat double precision",
          "lon double precision",
          "listing_count integer",
          "active_listing_count integer",
          "sources text[]",
          "best_price_czk bigint",
          "max_price_czk bigint",
          "price_on_request boolean",
          "first_seen_at timestamptz",
          "last_seen_at timestamptz",
          "status text",
          "top_floor text",
          "heating text[]",
          "insulation text",
          "reconstructed text",
          "reconstruction_year integer",
          "energy_class text",
          "match_confidence numeric",
          "relisted boolean",
          "probably_sold boolean",
          "sold_confirmed_at timestamptz");

  static final double LAT = 49.8209;

  @Autowired JdbcClient jdbc;
  @Autowired PropertyMatchingService matching;
  @Autowired InterestProfileSeeder interestProfiles;
  TestListings db;

  @BeforeEach
  void clean() {
    db = new TestListings(jdbc);
    db.truncate();
    jdbc.sql("delete from property").update();
    // the owner's .env: 7 M for both, top floor only, unknown floor kept
    db.profiles(7_000_000L, "{}", "{}", true, true);
  }

  @AfterEach
  void restore() {
    interestProfiles.seed();
  }

  static double north(double metres) {
    return LAT + metres / 111_195.0;
  }

  long pid(long listingId) {
    return jdbc.sql("select property_id from listing where id = :id")
        .param("id", listingId)
        .query(Long.class)
        .single();
  }

  Map<String, Object> property(long listingId) {
    return jdbc.sql("select * from v_property where property_id = :p")
        .param("p", pid(listingId))
        .query()
        .singleRow();
  }

  List<Long> interesting() {
    return jdbc.sql("select property_id from v_interest_properties order by property_id")
        .query(Long.class)
        .list();
  }

  static List<String> strings(Object array) throws SQLException {
    return List.of((String[]) ((Array) array).getArray());
  }

  @Test
  void theColumnsAreExactlyTheFrozenOnes() {
    assertThat(FrozenViewColumns.actual(jdbc, "v_property")).isEqualTo(FROZEN);
    assertThat(FrozenViewColumns.actual(jdbc, "v_interest_properties")).isEqualTo(FROZEN);
  }

  @Test
  void thePropertyMergesItsListings() throws SQLException {
    // idnes: exact location, detail read, top floor YES; bazos: approximate, cheaper, floor unknown
    long idnes =
        db.listing(
            "i1",
            "source",
            "idnes",
            "price_czk",
            5_000_000L,
            "detail_fetched_at",
            "2026-11-01T10:00:00Z",
            "heating",
            null,
            "energy_class",
            "C",
            "energy_class_evidence",
            "field");
    long bazos =
        db.listing(
            "z1",
            "source",
            "bazos",
            "price_czk",
            4_900_000L,
            "lat",
            north(1500),
            "top_floor",
            "UNKNOWN",
            "top_floor_evidence",
            null,
            "floor_np",
            null,
            "district",
            null,
            "first_seen_at",
            "2026-10-02T10:00:00Z",
            "last_seen_at",
            "2026-12-05T10:00:00Z");
    jdbc.sql("update listing set heating = '{GAS}', heating_evidence = 'text' where id = :id")
        .param("id", bazos)
        .update();
    long lone = db.listing("l1", "source", "remax", "city", "Opava", "lat", 49.94, "lon", 17.9);
    matching.rebuild();

    Map<String, Object> p = property(idnes);
    assertThat(pid(bazos)).isEqualTo(pid(idnes));
    assertThat(p)
        .containsEntry("property_type", "FLAT")
        .containsEntry("disposition", "2+kk")
        .containsEntry("city", "Ostrava")
        .containsEntry("district", "Ostrava-město")
        .containsEntry("lat", LAT)
        .containsEntry("listing_count", 2)
        .containsEntry("active_listing_count", 2)
        .containsEntry("best_price_czk", 4_900_000L)
        .containsEntry("max_price_czk", 5_000_000L)
        .containsEntry("price_on_request", false)
        .containsEntry("status", "ACTIVE")
        .containsEntry("top_floor", "YES")
        .containsEntry("energy_class", "C")
        .containsEntry("relisted", false);
    assertThat(strings(p.get("sources"))).containsExactly("bazos", "idnes");
    assertThat(strings(p.get("heating"))).containsExactly("GAS");
    assertThat((BigDecimal) p.get("usable_area_m2")).isEqualByComparingTo("50");
    assertThat((BigDecimal) p.get("match_confidence")).isEqualByComparingTo("0.7");
    assertThat(p.get("first_seen_at")).isNotNull();
    assertThat(p.get("last_seen_at").toString()).startsWith("2026-12-05");
    assertThat(property(lone).get("match_confidence")).isNull();
    assertThat(property(lone)).containsEntry("listing_count", 1);
  }

  @Test
  void theStatusIsActiveWhileAListingIsThenSoldThenRemoved() {
    long removed =
        db.listing(
            "a1",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-01T10:00:00Z",
            "removal_evidence",
            "absent_2_runs");
    long sold =
        db.listing(
            "b1",
            "source",
            "remax",
            "status",
            "SOLD_CONFIRMED",
            "removed_at",
            "2026-12-01T10:00:00Z",
            "removal_evidence",
            "remax_sold_badge",
            "price_czk",
            null,
            "lat",
            north(5),
            "first_seen_at",
            "2026-10-02T10:00:00Z");
    long active =
        db.listing(
            "c1",
            "source",
            "bezrealitky",
            "status",
            "MISSING",
            "missing_since",
            "2026-12-02T10:00:00Z",
            "price_czk",
            null,
            "price_on_request",
            true,
            "city",
            "Opava",
            "lat",
            49.94,
            "lon",
            17.9);
    long onlyRemoved =
        db.listing(
            "d1",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-01T10:00:00Z",
            "removal_evidence",
            "absent_2_runs",
            "city",
            "Karviná",
            "lat",
            49.85,
            "lon",
            18.54);
    matching.rebuild();
    assertThat(pid(sold)).isEqualTo(pid(removed));
    assertThat(property(removed))
        .containsEntry("status", "SOLD_CONFIRMED")
        .containsEntry("active_listing_count", 0)
        .containsEntry("best_price_czk", 5_000_000L);
    assertThat(property(active))
        .containsEntry("status", "ACTIVE")
        .containsEntry("price_on_request", true)
        .containsEntry("best_price_czk", null);
    assertThat(property(onlyRemoved)).containsEntry("status", "REMOVED");
    assertThat(property(onlyRemoved))
        .containsEntry("probably_sold", true)
        .containsEntry("sold_confirmed_at", null);
    assertThat(property(removed)).containsEntry("probably_sold", false);
    assertThat(property(removed).get("sold_confirmed_at")).isNotNull();
    assertThat(property(active)).containsEntry("probably_sold", false);
  }

  @Test
  void theInterestViewFiltersTheMergedValuesOfActiveProperties() {
    // a bazos flat with an unknown floor is of interest alone, but idnes says: not the top floor
    long idnesNo =
        db.listing(
            "i1",
            "source",
            "idnes",
            "top_floor",
            "NO",
            "floor_np",
            3,
            "top_floor_evidence",
            "fields");
    long bazosUnknown =
        db.listing(
            "z1",
            "source",
            "bazos",
            "lat",
            null,
            "lon",
            null,
            "top_floor",
            "UNKNOWN",
            "top_floor_evidence",
            null,
            "floor_np",
            null,
            "first_seen_at",
            "2026-10-02T10:00:00Z");
    // too dear on idnes, cheap enough on bezrealitky: the best price counts
    long dear =
        db.listing(
            "i2",
            "source",
            "idnes",
            "price_czk",
            7_400_000L,
            "city",
            "Opava",
            "lat",
            49.94,
            "lon",
            17.9);
    long cheap =
        db.listing(
            "b2",
            "source",
            "bezrealitky",
            "price_czk",
            6_900_000L,
            "city",
            "Opava",
            "lat",
            49.94,
            "lon",
            17.9,
            "first_seen_at",
            "2026-10-02T10:00:00Z");
    // removed, a rental and an unwatched watchlist-only listing: never of interest
    long removed =
        db.listing(
            "i3",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-01T10:00:00Z",
            "removal_evidence",
            "absent_2_runs",
            "city",
            "Karviná",
            "lat",
            49.85,
            "lon",
            18.54);
    long rental =
        db.listing(
            "i4",
            "source",
            "idnes",
            "last_detail_status",
            "NOT_SALE",
            "city",
            "Bohumín",
            "lat",
            49.90,
            "lon",
            18.35);
    long unwatched =
        db.listing(
            "w1",
            "source",
            "sreality",
            "partition_key",
            null,
            "city",
            "Orlová",
            "lat",
            49.87,
            "lon",
            18.43);
    db.watch(unwatched, false, null);
    long house =
        db.listing(
            "h1",
            "source",
            "idnes",
            "property_type",
            "HOUSE",
            "partition_key",
            "SALE/HOUSE/MSK",
            "disposition",
            null,
            "top_floor",
            null,
            "top_floor_evidence",
            null,
            "floor_np",
            null,
            "floors_total",
            null,
            "usable_area_m2",
            120,
            "city",
            "Frýdek-Místek",
            "lat",
            49.68,
            "lon",
            18.35);
    matching.rebuild();

    assertThat(pid(bazosUnknown)).isEqualTo(pid(idnesNo));
    assertThat(pid(cheap)).isEqualTo(pid(dear));
    assertThat(interesting()).containsExactlyInAnyOrder(pid(cheap), pid(house));
    assertThat(interesting()).doesNotContain(pid(removed), pid(rental), pid(unwatched));
    // v_interest_listings still lists the bazos flat itself
    assertThat(
            jdbc.sql("select count(*) from v_interest_listings where listing_id = :id")
                .param("id", bazosUnknown)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    // same columns and values as v_property
    assertThat(
            jdbc.sql(
                    "select count(*) from (select * from v_interest_properties except"
                        + " select * from v_property) x")
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void theListingViewsEndWithTheProperty() {
    long a = db.listing("i1", "source", "idnes");
    db.watch(a, true, null);
    long b =
        db.listing(
            "r1",
            "source",
            "remax",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-01T10:00:00Z",
            "removal_evidence",
            "absent_2_runs",
            "city",
            "Opava",
            "lat",
            49.94,
            "lon",
            17.9);
    matching.rebuild();
    for (String view : List.of("v_interest_listings", "v_watchlist", "v_rpt_listings")) {
      List<String> columns = FrozenViewColumns.actual(jdbc, view);
      assertThat(columns.subList(columns.size() - 2, columns.size()))
          .as(view)
          .isEqualTo(FrozenViewColumns.PROPERTY);
      Map<String, Object> row =
          jdbc.sql("select property_id, relisted from " + view + " where listing_id = :id")
              .param("id", a)
              .query()
              .singleRow();
      assertThat(row)
          .as(view)
          .containsEntry("property_id", pid(a))
          .containsEntry("relisted", false);
    }
    Map<String, Object> removed =
        jdbc.sql("select property_id, relisted from v_removed_listings").query().singleRow();
    assertThat(removed).containsEntry("property_id", pid(b)).containsEntry("relisted", false);
  }

  @Test
  void thePropertyViewsSelectOnlyFromTables() {
    List<String> views =
        List.of(
            "v_property",
            "v_interest_properties",
            "v_interest_listings",
            "v_watchlist",
            "v_rpt_listings",
            "v_removed_listings");
    List<Map<String, Object>> used =
        jdbc.sql(
                """
                select u.view_name, u.table_name, t.table_type
                from information_schema.view_table_usage u
                join information_schema.tables t
                  on t.table_schema = u.table_schema and t.table_name = u.table_name
                where u.view_name in (:views)
                """)
            .param("views", views)
            .query()
            .listOfRows();
    assertThat(used).extracting(u -> u.get("view_name")).containsAll(views);
    assertThat(used).allSatisfy(u -> assertThat(u.get("table_type")).isEqualTo("BASE TABLE"));
    String definitions =
        jdbc.sql("select string_agg(definition, ' ') from pg_views where viewname in (:views)")
            .param("views", views)
            .query(String.class)
            .single();
    assertThat(definitions).doesNotContain("tracker_ro");
  }

  @Test
  void aRelistedPropertyThatWentAgainIsProbablySold() {
    long first =
        db.listing(
            "a1",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "removed_at",
            "2026-11-01T10:00:00Z",
            "removal_evidence",
            "absent_2_runs");
    long second =
        db.listing(
            "a2",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "first_seen_at",
            "2026-11-02T10:00:00Z",
            "removed_at",
            "2026-12-01T10:00:00Z",
            "removal_evidence",
            "absent_2_runs");
    matching.rebuild();
    assertThat(pid(second)).isEqualTo(pid(first));
    assertThat(property(first))
        .containsEntry("status", "REMOVED")
        .containsEntry("relisted", true)
        .containsEntry("probably_sold", true)
        .containsEntry("sold_confirmed_at", null);
  }

  @Test
  void aSaleBeforeTrackingHasNoSaleDate() {
    long sold =
        db.listing(
            "b1",
            "source",
            "remax",
            "status",
            "SOLD_CONFIRMED",
            "removed_at",
            "2026-12-01T10:00:00Z",
            "removal_evidence",
            "remax_sold_badge",
            "sold_before_tracking",
            true);
    matching.rebuild();
    assertThat(property(sold))
        .containsEntry("status", "SOLD_CONFIRMED")
        .containsEntry("probably_sold", false)
        .containsEntry("sold_confirmed_at", null);
  }

  @Test
  void rentalsUnknownTypesAndUnwatchedWatchlistListingsAreNotProperties() {
    long rental = db.listing("n1", "source", "idnes", "last_detail_status", "NOT_SALE");
    long unknown =
        db.listing(
            "u1",
            "source",
            "bazos",
            "property_type",
            "UNKNOWN",
            "city",
            "Opava",
            "lat",
            null,
            "lon",
            null);
    long stale =
        db.listing(
            "w1",
            "source",
            "sreality",
            "partition_key",
            null,
            "city",
            "Karviná",
            "lat",
            49.85,
            "lon",
            18.54);
    long watched =
        db.listing(
            "w2",
            "source",
            "sreality",
            "partition_key",
            null,
            "city",
            "Havířov",
            "lat",
            49.78,
            "lon",
            18.43);
    db.watch(watched, true, null);
    long sale = db.listing("s1", "source", "remax", "city", "Frýdek", "lat", 49.68, "lon", 18.35);
    matching.rebuild();
    List<Long> inView =
        jdbc.sql("select property_id from v_property order by property_id")
            .query(Long.class)
            .list();
    assertThat(inView).containsExactlyInAnyOrder(pid(watched), pid(sale));
    assertThat(inView).doesNotContain(pid(rental), pid(unknown), pid(stale));
  }
}
