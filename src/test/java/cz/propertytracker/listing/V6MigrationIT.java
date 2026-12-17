package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.support.PostgisContainer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * {@code V6__not_sale_and_removal_repairs.sql} (FIX-D, re-review items 5-7) on rows stored by the
 * code before it (V1–V4): removal dates before the last sighting, watched URLs gone at their first
 * observation, the NOT_SALE detail status; and the script changes nothing when run again. Runs
 * Flyway by hand on a database of its own in the shared container (V5 is another package's).
 */
class V6MigrationIT {

  static final String DB = "v6_migration";
  static final String[] BEFORE = {
    "V1__init.sql",
    "V2__top_floor_evidence.sql",
    "V3__building_features.sql",
    "V4__sold_before_tracking_energy_evidence.sql"
  };
  static final String V6 = "V6__not_sale_and_removal_repairs.sql";

  @TempDir static Path migrations;
  static String url;
  static JdbcClient jdbc;

  @BeforeAll
  static void migrateToV4AndStoreOldRows() throws Exception {
    PostgreSQLContainer c = PostgisContainer.get();
    try (Connection admin =
            DriverManager.getConnection(c.getJdbcUrl(), c.getUsername(), c.getPassword());
        Statement st = admin.createStatement()) {
      st.execute("drop database if exists " + DB);
      st.execute("create database " + DB);
    }
    url = c.getJdbcUrl().replace("/" + c.getDatabaseName(), "/" + DB);
    for (String name : BEFORE) {
      copy(name);
    }
    flyway().migrate();
    jdbc =
        JdbcClient.create(
            new SingleConnectionDataSource(url, c.getUsername(), c.getPassword(), true));

    // idnes "inactive since" 12-05, but a crawl still listed it on 12-10 (the live case)
    insert("before-last", "SALE/FLAT/MSK", "REMOVED", "2026-12-10", "2026-12-05", null);
    // the same, and it had expired by the last sighting
    insert("expired", "SALE/FLAT/MSK", "REMOVED", "2026-12-10", "2026-12-05", "2026-12-08");
    // removed after the last sighting: right as it is
    insert("after-last", "SALE/FLAT/MSK", "REMOVED", "2026-12-10", "2026-12-11", null);
    // a sold card seen again after it was sold: right as it is
    insert("sold-seen", "SALE/FLAT/MSK", "SOLD_CONFIRMED", "2026-12-10", "2026-12-05", null);
    // watched URLs: gone at the first detail, and gone after an Active detail
    insert("watch-gone", null, "REMOVED", "2026-12-01", "2026-12-02", null);
    insert("watch-gone-later", null, "REMOVED", "2026-12-01", "2026-12-09", null);
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload)
            select id, first_seen_at, '{}'::jsonb from listing where external_id = 'watch-gone-later'
            """)
        .update();
    insert("crawled-gone", "SALE/FLAT/MSK", "REMOVED", "2026-12-01", "2026-12-02", null);

    copy(V6);
    flyway().migrate();
  }

  static Flyway flyway() {
    PostgreSQLContainer c = PostgisContainer.get();
    return Flyway.configure()
        .dataSource(url, c.getUsername(), c.getPassword())
        .locations("filesystem:" + migrations.toAbsolutePath())
        .load();
  }

  static void copy(String name) throws IOException {
    try (InputStream in = V6MigrationIT.class.getResourceAsStream("/db/migration/" + name)) {
      Files.copy(in, migrations.resolve(name));
    }
  }

  /** A listing first seen on 2026-12-01; dates are Prague noon. */
  static void insert(
      String id, String partition, String status, String lastSeen, String removed, String expires) {
    jdbc.sql(
            """
            insert into listing (source, external_id, url, partition_key, property_type, status,
              first_seen_at, last_seen_at, removed_at, removal_evidence, expires_at)
            values ('idnes', :id, 'https://example.test/' || :id, :partition, 'FLAT', :status,
              timestamptz '2026-12-01 12:00 Europe/Prague', cast(:lastSeen as timestamptz),
              cast(:removed as timestamptz),
              case when :status = 'SOLD_CONFIRMED' then 'remax_sold_badge'
                   else 'idnes_inactive_page' end,
              cast(:expires as timestamptz))
            """)
        .param("id", id)
        .param("partition", partition)
        .param("status", status)
        .param("lastSeen", noon(lastSeen))
        .param("removed", noon(removed))
        .param("expires", noon(expires))
        .update();
  }

  static String noon(String date) {
    return date == null ? null : date + " 12:00 Europe/Prague";
  }

  static Map<String, Object> row(String id) {
    return jdbc.sql("select * from listing where external_id = :id")
        .param("id", id)
        .query()
        .singleRow();
  }

  static Instant instant(Object timestamp) {
    return switch (timestamp) {
      case java.sql.Timestamp t -> t.toInstant();
      case OffsetDateTime t -> t.toInstant();
      default -> throw new IllegalArgumentException("not a timestamp: " + timestamp);
    };
  }

  @Test
  void aRemovalBeforeTheLastSightingMovesToTheLastSighting() {
    Map<String, Object> r = row("before-last");
    assertThat(r.get("removed_at")).isEqualTo(r.get("last_seen_at"));
    assertThat(r.get("removal_evidence")).isEqualTo("idnes_inactive_page");
    assertThat(
            jdbc.sql(
                    "select count(*) from listing where status = 'REMOVED'"
                        + " and removed_at < last_seen_at")
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void theEvidenceBecomesExpiredWhenItExpiredByTheNewDate() {
    Map<String, Object> r = row("expired");
    assertThat(r.get("removed_at")).isEqualTo(r.get("last_seen_at"));
    assertThat(r.get("removal_evidence")).isEqualTo("expired");
  }

  @Test
  void otherRemovalDatesStay() {
    assertThat(instant(row("after-last").get("removed_at")))
        .isEqualTo(Instant.parse("2026-12-11T11:00:00Z"));
    assertThat(instant(row("sold-seen").get("removed_at")))
        .isEqualTo(Instant.parse("2026-12-05T11:00:00Z"));
  }

  @Test
  void aWatchedUrlGoneAtItsFirstObservationIsFlagged() {
    assertThat(row("watch-gone").get("sold_before_tracking")).isEqualTo(true);
    assertThat(row("watch-gone-later").get("sold_before_tracking")).isEqualTo(false);
    assertThat(row("crawled-gone").get("sold_before_tracking")).isEqualTo(false);
    assertThat(row("before-last").get("sold_before_tracking")).isEqualTo(false);
  }

  @Test
  void notSaleIsADetailStatusNow() {
    jdbc.sql("update listing set last_detail_status = 'NOT_SALE' where external_id = 'after-last'")
        .update();
    assertThat(row("after-last").get("last_detail_status")).isEqualTo("NOT_SALE");
    assertThatThrownBy(() ->
            jdbc.sql(
                    "update listing set last_detail_status = 'BOGUS'"
                        + " where external_id = 'after-last'")
                .update())
        .hasMessageContaining("listing_last_detail_status_ck");
  }

  @Test
  void runningTheScriptAgainChangesNothing() throws Exception {
    String snapshot =
        "select string_agg(external_id || '|' || coalesce(removed_at::text, '-') || '|'"
            + " || coalesce(removal_evidence, '-') || '|' || sold_before_tracking, ','"
            + " order by external_id) from listing";
    String before = jdbc.sql(snapshot).query(String.class).single();
    String script;
    try (InputStream in = V6MigrationIT.class.getResourceAsStream("/db/migration/" + V6)) {
      script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    PostgreSQLContainer c = PostgisContainer.get();
    try (Connection conn = DriverManager.getConnection(url, c.getUsername(), c.getPassword());
        Statement st = conn.createStatement()) {
      st.execute(script);
    }
    assertThat(jdbc.sql(snapshot).query(String.class).single()).isEqualTo(before);
    assertThat(List.of(before.split(","))).hasSize(7);
  }
}
