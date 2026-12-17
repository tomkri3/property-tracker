package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.support.PostgisContainer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * {@code V9__new_inbox_and_bargains.sql}: every listing that exists when it runs counts as seen
 * (the inbox starts empty), a listing stored afterwards does not, and the bargain profile holds the
 * defaults. Runs Flyway by hand on a database of its own, V1 to V8 first with listings in it.
 */
class V9MigrationIT {

  static final String DB = "v9_migration";

  @TempDir static Path migrations;
  static JdbcClient jdbc;
  static String url;

  @BeforeAll
  static void migrateToV8StoreListingsThenV9() throws Exception {
    PostgreSQLContainer c = PostgisContainer.get();
    try (Connection admin =
            DriverManager.getConnection(c.getJdbcUrl(), c.getUsername(), c.getPassword());
        Statement st = admin.createStatement()) {
      st.execute("drop database if exists " + DB);
      st.execute("create database " + DB);
    }
    url = c.getJdbcUrl().replace("/" + c.getDatabaseName(), "/" + DB);
    for (String name :
        List.of(
            "V1__init.sql",
            "V2__top_floor_evidence.sql",
            "V3__building_features.sql",
            "V4__sold_before_tracking_energy_evidence.sql",
            "V5__heating_central.sql",
            "V6__not_sale_and_removal_repairs.sql",
            "V7__property.sql",
            "V8__watchlist_fetch_budget.sql")) {
      copy(name);
    }
    flyway().migrate();
    jdbc =
        JdbcClient.create(
            new SingleConnectionDataSource(url, c.getUsername(), c.getPassword(), true));
    insert("old-1", "ACTIVE");
    insert("old-2", "REMOVED");

    copy("V9__new_inbox_and_bargains.sql");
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
    try (InputStream in = V9MigrationIT.class.getResourceAsStream("/db/migration/" + name)) {
      Files.copy(in, migrations.resolve(name));
    }
  }

  static void insert(String id, String status) {
    jdbc.sql(
            """
            insert into listing (source, external_id, url, partition_key, property_type, status,
              first_seen_at, last_seen_at, removed_at, removal_evidence)
            values ('idnes', :id, 'https://example.test/' || :id, 'SALE/FLAT/MSK', 'FLAT', :status,
              timestamptz '2026-12-01 12:00 Europe/Prague', timestamptz '2026-12-02 12:00 Europe/Prague',
              case when :status = 'REMOVED' then timestamptz '2026-12-02 12:00 Europe/Prague' end,
              case when :status = 'REMOVED' then 'idnes_inactive_page' end)
            """)
        .param("id", id)
        .param("status", status)
        .update();
  }

  @Test
  void everyListingThatExistedIsSeen() {
    List<String> seen =
        jdbc.sql(
                "select l.external_id from listing_seen s join listing l on l.id = s.listing_id"
                    + " order by 1")
            .query(String.class)
            .list();

    assertThat(seen).containsExactly("old-1", "old-2");
  }

  @Test
  void aListingStoredAfterTheMigrationIsNew() {
    insert("after", "ACTIVE");

    Long unseen =
        jdbc.sql(
                "select count(*) from listing l where not exists (select 1 from listing_seen s"
                    + " where s.listing_id = l.id)")
            .query(Long.class)
            .single();

    assertThat(unseen).isEqualTo(1);
  }

  @Test
  void deletingAListingDeletesItsSeenRow() {
    insert("temp", "ACTIVE");
    long id =
        jdbc.sql("select id from listing where external_id = 'temp'").query(Long.class).single();
    jdbc.sql("insert into listing_seen (listing_id) values (:id)").param("id", id).update();

    jdbc.sql("delete from listing where id = :id").param("id", id).update();

    assertThat(
            jdbc.sql("select count(*) from listing_seen where listing_id = :id")
                .param("id", id)
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void theBargainProfileHoldsTheDefaults() {
    var row = jdbc.sql("select * from bargain_profile").query().singleRow();

    assertThat(row.get("below_median_pct").toString()).startsWith("15");
    assertThat(row.get("min_comparables")).isEqualTo(5);
    assertThat(row.get("price_drop_pct").toString()).startsWith("5");
  }
}
