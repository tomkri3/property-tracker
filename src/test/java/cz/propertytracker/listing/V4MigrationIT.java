package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.support.PostgisContainer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * {@code V4__sold_before_tracking_energy_evidence.sql} on rows stored by the phase-1 code (V1–V3):
 * the backfill of {@code sold_before_tracking}, the energy class evidence and the repairs of
 * removal dates and negative floors. Runs Flyway by hand on a database of its own in the shared
 * container.
 */
class V4MigrationIT {

  static final String DB = "v4_migration";
  static final String[] BEFORE = {
    "V1__init.sql", "V2__top_floor_evidence.sql", "V3__building_features.sql"
  };
  static final String V4 = "V4__sold_before_tracking_energy_evidence.sql";

  @TempDir static Path migrations;
  static String url;
  static JdbcClient jdbc;

  @BeforeAll
  static void migrateToV3AndStoreOldRows() throws Exception {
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
    SingleConnectionDataSource ds =
        new SingleConnectionDataSource(url, c.getUsername(), c.getPassword(), true);
    jdbc = JdbcClient.create(ds);

    // RE/MAX card first seen sold (no price row), a listing sold after we saw it, a relisted one,
    // an idnes listing "inactive since" before we first saw it, an energy class, idnes floors
    insert("sold-first", "remax", "SOLD_CONFIRMED", "2026-12-10T10:00:00Z", "2026-12-10T10:00:00Z");
    insert("sold-later", "remax", "SOLD_CONFIRMED", "2026-12-01T10:00:00Z", "2026-12-10T10:00:00Z");
    insert("removed-early", "idnes", "REMOVED", "2026-12-10T10:00:00Z", "2026-11-10T00:00:00Z");
    insert("active", "idnes", "ACTIVE", "2026-12-10T10:00:00Z", null);
    jdbc.sql(
            "update listing set energy_class = 'B', floor_np = -2, floors_total = 4"
                + " where external_id = 'active'")
        .update();
    insert("np-range", "idnes", "ACTIVE", "2026-12-10T10:00:00Z", null);
    jdbc.sql("update listing set floor_np = -5 where external_id = 'np-range'").update();
    insert("odd", "remax", "ACTIVE", "2026-12-10T10:00:00Z", null);
    jdbc.sql("update listing set floor_np = -1 where external_id = 'odd'").update();
    detail("active", "{\"params\": {\"Podlaží\": \"2.-3. patro\"}}");
    detail("np-range", "{\"params\": {\"Podlaží\": \"4.-5. NP\"}}");

    copy(V4);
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
    try (InputStream in = V4MigrationIT.class.getResourceAsStream("/db/migration/" + name)) {
      Files.copy(in, migrations.resolve(name));
    }
  }

  static void insert(String id, String source, String status, String firstSeen, String removedAt) {
    jdbc.sql(
            """
            insert into listing (source, external_id, url, partition_key, property_type, status,
              first_seen_at, last_seen_at, removed_at, removal_evidence)
            values (:source, :id, 'https://example.test/' || :id, 'SALE/FLAT/MSK', 'FLAT',
              :status, cast(:first as timestamptz), cast(:first as timestamptz),
              cast(:removed as timestamptz),
              case when :status = 'ACTIVE' then null else 'http_404' end)
            """)
        .param("source", source)
        .param("id", id)
        .param("status", status)
        .param("first", firstSeen)
        .param("removed", removedAt)
        .update();
  }

  static void detail(String id, String payload) {
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload)
            select id, first_seen_at, cast(:payload as jsonb) from listing where external_id = :id
            """)
        .param("id", id)
        .param("payload", payload)
        .update();
  }

  static Map<String, Object> row(String id) {
    return jdbc.sql("select * from listing where external_id = :id")
        .param("id", id)
        .query()
        .singleRow();
  }

  @Test
  void soldConfirmedRowsSoldWhenFirstSeenAreFlagged() {
    assertThat(row("sold-first").get("sold_before_tracking")).isEqualTo(true);
    assertThat(row("sold-later").get("sold_before_tracking")).isEqualTo(false);
    assertThat(row("active").get("sold_before_tracking")).isEqualTo(false);
  }

  @Test
  void aRemovalBeforeTheFirstSightingMovesToTheFirstSighting() {
    Map<String, Object> r = row("removed-early");
    assertThat(r.get("removed_at")).isEqualTo(r.get("first_seen_at"));
    assertThat(r.get("sold_before_tracking")).isEqualTo(false);
  }

  @Test
  void anExistingEnergyClassCountsAsTextUntilReprocessed() {
    assertThat(row("active").get("energy_class_evidence")).isEqualTo("text");
    assertThat(row("sold-first").get("energy_class_evidence")).isNull();
  }

  @Test
  void idnesFloorRangesGetTheirUpperFloorOtherNegativesGo() {
    assertThat(row("active").get("floor_np")).isEqualTo(4); // "2.-3. patro": 3rd floor = 4th NP
    assertThat(row("np-range").get("floor_np")).isEqualTo(5); // "4.-5. NP"
    assertThat(row("odd").get("floor_np")).isNull();
  }

  @Test
  void theNewConstraintsHold() throws SQLException {
    assertThat(
            jdbc.sql(
                    "select count(*) from listing where floor_np < 0"
                        + " or (energy_class is null) <> (energy_class_evidence is null)")
                .query(Integer.class)
                .single())
        .isZero();
  }
}
