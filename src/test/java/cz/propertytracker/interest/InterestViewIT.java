package cz.propertytracker.interest;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code R__20_interest.sql}: rows, flags and computed columns of {@code v_interest_listings}. */
@WatchlistIntegrationTest
class InterestViewIT {

  @Autowired JdbcClient jdbc;
  TestListings db;

  @BeforeEach
  void clean() {
    db = new TestListings(jdbc);
    db.truncate();
    // the .env of the owner: 7 M for both, top floor only, unknown floor kept
    db.profiles(7_000_000L, "{}", "{}", true, true);
  }

  List<String> ids() {
    return jdbc.sql(
            "select external_id from v_interest_listings order by external_id collate \"C\"")
        .query(String.class)
        .list();
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql("select * from v_interest_listings where external_id = :e")
        .param("e", externalId)
        .query()
        .singleRow();
  }

  static List<String> flags(Object array) throws SQLException {
    return List.of((String[]) ((Array) array).getArray());
  }

  @Test
  void theColumnsAreExactlyThoseOfContractsSection52() {
    // §5.2, then the property columns (P2-A, V7)
    List<String> frozen = FrozenViewColumns.withProperty(FrozenViewColumns.interestListings());
    assertThat(frozen).hasSize(42);
    assertThat(FrozenViewColumns.actual(jdbc, "v_interest_listings")).isEqualTo(frozen);
    // FEAT: the building features, then P2-A's property_id and relisted end the view
    assertThat(frozen.subList(FrozenViewColumns.SHARED, 40)).isEqualTo(FrozenViewColumns.FEATURES);
    assertThat(frozen.subList(40, 42)).isEqualTo(FrozenViewColumns.PROPERTY);
  }

  @Test
  void aPriceAboveTheLimitIsExcludedAndTheLimitItselfIncluded() {
    db.listing("cheap", "price_czk", 6_999_999L);
    db.listing("limit", "price_czk", 7_000_000L);
    db.listing("dear", "price_czk", 7_000_001L);
    db.listing("house-dear", "property_type", "HOUSE", "price_czk", 9_000_000L);
    db.listing("house-ok", "property_type", "HOUSE", "price_czk", 6_000_000L);

    assertThat(ids()).containsExactly("cheap", "house-ok", "limit");
  }

  @Test
  void aPriceOnRequestIsIncludedAndFlagged() throws SQLException {
    db.listing(
        "onreq", "price_czk", null, "price_on_request", true, "price_note", "Cena na vyžádání");
    db.listing("unknown", "price_czk", null);

    assertThat(ids()).containsExactly("onreq", "unknown");
    Map<String, Object> r = row("onreq");
    assertThat(flags(r.get("flags"))).containsExactly("PRICE_ON_REQUEST");
    assertThat(r.get("price_on_request")).isEqualTo(true);
    assertThat(r.get("price_note")).isEqualTo("Cena na vyžádání");
    assertThat(r.get("price_per_m2")).isNull();
    assertThat(flags(row("unknown").get("flags"))).containsExactly("PRICE_UNKNOWN");
  }

  @Test
  void topFloorYesIsIncludedNoExcludedUnknownIncludedAndFlagged() throws SQLException {
    db.listing("yes");
    db.listing("no", "top_floor", "NO", "floor_np", 2);
    db.listing("unknown", "top_floor", "UNKNOWN", "top_floor_evidence", null, "floors_total", null);
    db.listing("never", "top_floor", null, "top_floor_evidence", null, "floor_np", null);
    db.listing("odd", "top_floor", "UNKNOWN", "top_floor_evidence", "inconsistent", "floor_np", 9);

    assertThat(ids()).containsExactly("never", "odd", "unknown", "yes");
    assertThat(flags(row("yes").get("flags"))).isEmpty();
    assertThat(flags(row("unknown").get("flags"))).containsExactly("FLOOR_UNKNOWN");
    assertThat(flags(row("never").get("flags"))).containsExactly("FLOOR_UNKNOWN");
  }

  @Test
  void unknownFloorsAreExcludedWithoutIncludeUnknownFloor() {
    db.profileValue("FLAT", "include_unknown_floor", false);
    db.listing("yes");
    db.listing("no", "top_floor", "NO", "floor_np", 2);
    db.listing("unknown", "top_floor", "UNKNOWN", "top_floor_evidence", null);
    db.listing("never", "top_floor", null, "top_floor_evidence", null);
    db.listing("house", "property_type", "HOUSE", "top_floor", null, "top_floor_evidence", null);

    assertThat(ids()).containsExactly("house", "yes");
  }

  @Test
  void everyFloorCountsWithoutTopFloorOnly() {
    db.profileValue("FLAT", "top_floor_only", false);
    db.profileValue("FLAT", "include_unknown_floor", false);
    db.listing("yes");
    db.listing("no", "top_floor", "NO", "floor_np", 2);
    db.listing("unknown", "top_floor", "UNKNOWN", "top_floor_evidence", null);

    assertThat(ids()).containsExactly("no", "unknown", "yes");
  }

  @Test
  void districtsAndDispositionsFilterButUnknownValuesStay() throws SQLException {
    db.profiles(7_000_000L, "{2+kk,3+1}", "{Ostrava-město,Frýdek-Místek}", true, true);
    db.listing("in");
    db.listing("fm", "district", "Frýdek-Místek", "disposition", "3+1");
    db.listing("karvina", "district", "Karviná");
    db.listing("big", "disposition", "4+1");
    db.listing("nodistrict", "district", null);
    db.listing("nodisp", "disposition", null);
    db.listing("house-karvina", "property_type", "HOUSE", "district", "Karviná");
    db.listing(
        "house-fm", "property_type", "HOUSE", "district", "Frýdek-Místek", "disposition", null);

    assertThat(ids()).containsExactly("fm", "house-fm", "in", "nodisp", "nodistrict");
    assertThat(flags(row("nodistrict").get("flags"))).containsExactly("DISTRICT_UNKNOWN");
    assertThat(flags(row("nodisp").get("flags"))).containsExactly("DISPOSITION_UNKNOWN");
    assertThat(flags(row("house-fm").get("flags"))).containsExactly("LAND_UNKNOWN");
  }

  @Test
  void minimumAreaAndLandKeepUnknownValues() throws SQLException {
    db.profileValue("FLAT", "min_area_m2", new BigDecimal("45"));
    db.profileValue("HOUSE", "min_land_m2", new BigDecimal("500"));
    db.listing("roomy", "usable_area_m2", 60);
    db.listing("small", "usable_area_m2", 40);
    db.listing("noarea", "usable_area_m2", null);
    db.listing("garden", "property_type", "HOUSE", "land_area_m2", 800);
    db.listing("yard", "property_type", "HOUSE", "land_area_m2", 200);
    db.listing("noland", "property_type", "HOUSE", "land_area_m2", null);

    assertThat(ids()).containsExactly("garden", "noarea", "noland", "roomy");
    assertThat(flags(row("noarea").get("flags"))).containsExactly("AREA_UNKNOWN");
  }

  @Test
  void onlyActiveAndMissingListingsOfAProfiledType() throws SQLException {
    db.listing("active");
    db.listing(
        "missing", "status", "MISSING", "missing_since", "2026-12-02T10:00:00Z", "reserved", true);
    db.listing(
        "removed",
        "status",
        "REMOVED",
        "removed_at",
        "2026-12-03T10:00:00Z",
        "removal_evidence",
        "http_404");
    db.listing(
        "sold",
        "status",
        "SOLD_CONFIRMED",
        "removed_at",
        "2026-12-03T10:00:00Z",
        "removal_evidence",
        "remax_sold_badge");
    db.listing("untyped", "property_type", "UNKNOWN", "partition_key", null);

    assertThat(ids()).containsExactly("active", "missing");
    assertThat(flags(row("missing").get("flags"))).containsExactly("RESERVED", "MISSING");
  }

  @Test
  void aListingNoCrawlCoversCountsOnlyWhileActivelyWatched() {
    db.listing("crawled");
    db.listing("crawled-unwatched", "partition_key", null);
    long watched = db.listing("watched", "partition_key", null);
    db.watch(watched, true, null);
    long unwatched = db.listing("unwatched", "partition_key", null);
    db.watch(unwatched, false, null);
    long crawledInactive = db.listing("crawled-inactive-watch");
    db.watch(crawledInactive, false, null);

    assertThat(ids()).containsExactly("crawled", "crawled-inactive-watch", "watched");
  }

  @Test
  void noLimitsMeansEveryActiveListing() {
    db.profiles(null, "{}", "{}", false, true);
    db.listing("dear", "price_czk", 20_000_000L, "top_floor", "NO", "floor_np", 1);
    db.listing("house", "property_type", "HOUSE", "price_czk", 30_000_000L);

    assertThat(ids()).containsExactly("dear", "house");
  }

  @Test
  void computedColumnsFollowTheSharedDefinitions() throws SQLException {
    long id =
        db.listing(
            "drop",
            "price_czk",
            4_500_000L,
            "first_seen_at",
            "2026-10-01T10:00:00Z",
            "source_created_at",
            "2026-09-30T08:00:00Z");
    db.price(id, "2026-10-01T10:00:00Z", 5_000_000L);
    db.price(id, "2026-10-15T10:00:00Z", null);
    db.price(id, "2026-11-01T10:00:00Z", 4_500_000L);

    Map<String, Object> r = row("drop");
    assertThat(r.get("listing_id")).isEqualTo(id);
    assertThat(r.get("first_price_czk")).isEqualTo(5_000_000L);
    assertThat((BigDecimal) r.get("price_change_pct")).isEqualByComparingTo("-10.0");
    assertThat((BigDecimal) r.get("price_per_m2")).isEqualByComparingTo("90000");
    assertThat(flags(r.get("flags"))).containsExactly("PRICE_DROP");
    assertThat(r.get("lat")).isEqualTo(49.8209);
    assertThat(r.get("lon")).isEqualTo(18.2625);
    int expectedDays =
        jdbc.sql("select (now() at time zone 'Europe/Prague')::date - date '2026-10-01'")
            .query(Integer.class)
            .single();
    assertThat(r.get("days_on_market")).isEqualTo(expectedDays);
    assertThat(r.get("source_created_at")).isNotNull();
  }

  @Test
  void theViewReadsOnlyTables() {
    List<Map<String, Object>> used =
        jdbc.sql(
                """
                select u.table_name, t.table_type
                from information_schema.view_table_usage u
                join information_schema.tables t
                  on t.table_schema = u.table_schema and t.table_name = u.table_name
                where u.view_name = 'v_interest_listings'
                """)
            .query()
            .listOfRows();
    assertThat(used)
        .extracting(u -> u.get("table_name"))
        .containsExactlyInAnyOrder("listing", "listing_price", "interest_profile", "watchlist");
    assertThat(used).allSatisfy(u -> assertThat(u.get("table_type")).isEqualTo("BASE TABLE"));
    assertThat(
            jdbc.sql("select definition from pg_views where viewname = 'v_interest_listings'")
                .query(String.class)
                .single())
        .doesNotContain("tracker_ro");
  }
}
