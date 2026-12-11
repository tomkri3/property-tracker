package cz.propertytracker.watchlist;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.interest.FrozenViewColumns;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code R__30_watchlist.sql}: rows and columns of {@code v_watchlist}. */
@WatchlistIntegrationTest
class WatchlistViewIT {

  @Autowired JdbcClient jdbc;
  TestListings db;

  @BeforeEach
  void clean() {
    db = new TestListings(jdbc);
    db.truncate();
    db.profiles(7_000_000L, "{}", "{}", true, true);
  }

  static java.time.Instant instant(Object timestamp) {
    return switch (timestamp) {
      case java.sql.Timestamp t -> t.toInstant();
      case OffsetDateTime t -> t.toInstant();
      default -> throw new IllegalArgumentException("not a timestamp: " + timestamp);
    };
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql("select * from v_watchlist where external_id = :e")
        .param("e", externalId)
        .query()
        .singleRow();
  }

  @Test
  void theColumnsAreExactlyThoseOfContractsSection53() {
    // §5.3, then the property columns (P2-A, V7)
    List<String> frozen = FrozenViewColumns.withProperty(FrozenViewColumns.watchlist());
    assertThat(frozen).hasSize(50);
    List<String> actual = FrozenViewColumns.actual(jdbc, "v_watchlist");
    assertThat(actual).isEqualTo(frozen);
    List<String> interest = FrozenViewColumns.actual(jdbc, "v_interest_listings");
    // columns 1-33 are those of v_interest_listings, 42-48 its building features 34-40, 49-50 its
    // property columns 41-42
    assertThat(actual.subList(0, 33)).isEqualTo(interest.subList(0, 33));
    assertThat(actual.subList(41, 48)).isEqualTo(interest.subList(33, 40));
    assertThat(actual.subList(41, 48)).isEqualTo(FrozenViewColumns.FEATURES);
    assertThat(actual.subList(48, 50)).isEqualTo(interest.subList(40, 42));
  }

  @Test
  void oneRowPerActiveWatchWhateverTheStatusOrTheProfile() {
    db.watch(db.listing("active", "price_czk", 9_900_000L), true, "pěkný výhled");
    db.watch(
        db.listing(
            "removed",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-03T10:00:00Z",
            "removal_evidence",
            "http_404",
            "last_detail_status",
            "NOT_FOUND"),
        true,
        null);
    db.watch(db.listing("unwatched"), false, null);
    db.listing("notwatched");
    db.watch(
        db.listing(
            "sreality", "source", "sreality", "partition_key", null, "property_type", "UNKNOWN"),
        true,
        null);

    assertThat(
            jdbc.sql("select external_id from v_watchlist order by external_id collate \"C\"")
                .query(String.class)
                .list())
        .containsExactly("active", "removed", "sreality");
    Map<String, Object> removed = row("removed");
    assertThat(removed.get("status")).isEqualTo("REMOVED");
    assertThat(removed.get("removal_evidence")).isEqualTo("http_404");
    assertThat(removed.get("last_detail_status")).isEqualTo("NOT_FOUND");
    assertThat(instant(removed.get("removed_at"))).hasToString("2026-12-03T10:00:00Z");
    Map<String, Object> active = row("active");
    assertThat(active.get("note")).isEqualTo("pěkný výhled");
    assertThat(active.get("added_via")).isEqualTo("claude-session");
    assertThat(instant(active.get("added_at"))).hasToString("2026-12-05T09:00:00Z");
  }

  @Test
  void priceSummaryFlagsAndLastCheckedAt() throws SQLException {
    long id =
        db.listing(
            "w",
            "price_czk",
            null,
            "price_on_request",
            true,
            "top_floor",
            null,
            "top_floor_evidence",
            null,
            "last_seen_at",
            "2026-12-01T10:00:00Z",
            "detail_fetched_at",
            "2026-12-08T10:00:00Z");
    db.price(id, "2026-10-01T10:00:00Z", 6_000_000L);
    db.price(id, "2026-11-01T10:00:00Z", null);
    db.watch(id, true, null);
    long never = db.listing("crawled", "last_seen_at", "2026-12-09T10:00:00Z");
    db.watch(never, true, null);

    Map<String, Object> w = row("w");
    assertThat(w.get("price_points")).isEqualTo(2);
    assertThat(w.get("first_price_czk")).isEqualTo(6_000_000L);
    assertThat(w.get("price_change_pct")).isNull();
    assertThat((String[]) ((Array) w.get("flags")).getArray())
        .containsExactly("PRICE_ON_REQUEST", "FLOOR_UNKNOWN");
    assertThat(instant(w.get("last_checked_at"))).hasToString("2026-12-08T10:00:00Z");
    Map<String, Object> crawled = row("crawled");
    assertThat(crawled.get("price_points")).isEqualTo(0);
    assertThat(crawled.get("first_price_czk")).isNull();
    assertThat((BigDecimal) crawled.get("price_per_m2")).isEqualByComparingTo("100000");
    assertThat(instant(crawled.get("last_checked_at"))).hasToString("2026-12-09T10:00:00Z");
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
                where u.view_name = 'v_watchlist'
                """)
            .query()
            .listOfRows();
    assertThat(used)
        .extracting(u -> u.get("table_name"))
        .containsExactlyInAnyOrder("listing", "listing_price", "watchlist");
    assertThat(used).allSatisfy(u -> assertThat(u.get("table_type")).isEqualTo("BASE TABLE"));
    assertThat(
            jdbc.sql("select definition from pg_views where viewname = 'v_watchlist'")
                .query(String.class)
                .single())
        .doesNotContain("tracker_ro");
  }
}
