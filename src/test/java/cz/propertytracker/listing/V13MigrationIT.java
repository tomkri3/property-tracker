package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
 * {@code V13__land.sql}: the type and partition CHECKs accept LAND, and nothing else becomes
 * allowed; rows stored before it survive. Runs Flyway by hand on a database of its own, V1 to V12
 * first with a flat and a house in it.
 */
class V13MigrationIT {

  static final String DB = "v13_migration";

  @TempDir static Path migrations;
  static JdbcClient jdbc;

  @BeforeAll
  static void migrateToV12StoreListingsThenV13() throws Exception {
    PostgreSQLContainer c = PostgisContainer.get();
    try (Connection admin =
            DriverManager.getConnection(c.getJdbcUrl(), c.getUsername(), c.getPassword());
        Statement st = admin.createStatement()) {
      st.execute("drop database if exists " + DB);
      st.execute("create database " + DB);
    }
    String url = c.getJdbcUrl().replace("/" + c.getDatabaseName(), "/" + DB);
    for (String name :
        List.of(
            "V1__init.sql",
            "V2__top_floor_evidence.sql",
            "V3__building_features.sql",
            "V4__sold_before_tracking_energy_evidence.sql",
            "V5__heating_central.sql",
            "V6__not_sale_and_removal_repairs.sql",
            "V7__property.sql",
            "V8__watchlist_fetch_budget.sql",
            "V9__new_inbox_and_bargains.sql",
            "V11__bargain_quality.sql",
            "V12__listing_event.sql")) {
      copy(name);
    }
    flyway(url).migrate();
    jdbc =
        JdbcClient.create(
            new SingleConnectionDataSource(url, c.getUsername(), c.getPassword(), true));
    insert("flat", "SALE/FLAT/MSK", "FLAT");
    insert("house", "SALE/HOUSE/MSK", "HOUSE");
    assertThatThrownBy(() -> insert("early-land", "SALE/LAND/MSK", "LAND"))
        .as("LAND is refused before V13")
        .hasMessageContaining("listing_partition_key_ck");

    copy("V13__land.sql");
    flyway(url).migrate();
  }

  static Flyway flyway(String url) {
    PostgreSQLContainer c = PostgisContainer.get();
    return Flyway.configure()
        .dataSource(url, c.getUsername(), c.getPassword())
        .locations("filesystem:" + migrations.toAbsolutePath())
        .load();
  }

  static void copy(String name) throws IOException {
    try (InputStream in = V13MigrationIT.class.getResourceAsStream("/db/migration/" + name)) {
      Files.copy(in, migrations.resolve(name));
    }
  }

  static void insert(String id, String partition, String type) {
    jdbc.sql(
            """
            insert into listing (source, external_id, url, partition_key, property_type, status,
              first_seen_at, last_seen_at)
            values ('idnes', :id, 'https://example.test/' || :id, :partition, :type, 'ACTIVE',
              timestamptz '2026-12-01 12:00 Europe/Prague', timestamptz '2026-12-02 12:00 Europe/Prague')
            """)
        .param("id", id)
        .param("partition", partition)
        .param("type", type)
        .update();
  }

  @Test
  void rowsStoredBeforeSurvive() {
    assertThat(
            jdbc.sql("select external_id from listing order by external_id")
                .query(String.class)
                .list())
        .containsExactly("flat", "house");
  }

  @Test
  void aLandListingAndPartitionAreAccepted() {
    insert("land", "SALE/LAND/MSK", "LAND");
    assertThat(
            jdbc.sql("select property_type from listing where external_id = 'land'")
                .query(String.class)
                .single())
        .isEqualTo("LAND");
    jdbc.sql(
            "insert into crawl_run (source, kind, mode, partition, status, started_at)"
                + " values ('idnes', 'FULL', 'FULL', 'SALE/LAND/MSK', 'RUNNING', now())")
        .update();
  }

  @Test
  void otherTypesAndPartitionsAreStillRefused() {
    assertThatThrownBy(() -> insert("x1", "SALE/GARAGE/MSK", "FLAT"))
        .hasMessageContaining("listing_partition_key_ck");
    assertThatThrownBy(() -> insert("x2", "SALE/LAND/MSK", "GARAGE"))
        .hasMessageContaining("listing_property_type_ck");
    assertThatThrownBy(() -> insert("x3", "RENT/LAND/MSK", "LAND"))
        .hasMessageContaining("listing_partition_key_ck");
    assertThatThrownBy(() ->
            jdbc.sql(
                    "insert into crawl_run (source, kind, mode, partition, status, started_at)"
                        + " values ('idnes', 'FULL', 'FULL', 'SALE/GARAGE/MSK', 'RUNNING', now())")
                .update())
        .hasMessageContaining("crawl_run_partition_ck");
  }

  @Test
  void aLandInterestProfileIsAllowedButNotCreated() {
    assertThat(
            jdbc.sql("select count(*) from interest_profile where property_type = 'LAND'")
                .query(Long.class)
                .single())
        .isZero();
    jdbc.sql("insert into interest_profile (property_type) values ('LAND')").update();
    assertThatThrownBy(() ->
            jdbc.sql("insert into interest_profile (property_type) values ('GARAGE')").update())
        .hasMessageContaining("interest_profile_type_ck");
  }
}
