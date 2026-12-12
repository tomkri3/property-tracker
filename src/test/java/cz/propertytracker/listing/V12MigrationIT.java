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
 * {@code V12__listing_event.sql}: removals and confirmed sales that exist when it runs become
 * approximate events at their {@code removed_at}; listings sold or gone before tracking, active
 * ones and the rest (reservations, same-listing relists) get none. Runs Flyway by hand on a
 * database of its own, V1 to V9 and V11 first with listings in it.
 */
class V12MigrationIT {

  static final String DB = "v12_migration";

  @TempDir static Path migrations;
  static JdbcClient jdbc;
  static String url;

  @BeforeAll
  static void migrateToV11StoreListingsThenV12() throws Exception {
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
            "V8__watchlist_fetch_budget.sql",
            "V9__new_inbox_and_bargains.sql",
            "V11__bargain_quality.sql")) {
      copy(name);
    }
    flyway().migrate();
    jdbc =
        JdbcClient.create(
            new SingleConnectionDataSource(url, c.getUsername(), c.getPassword(), true));
    insert("active", "ACTIVE", null);
    insert("removed", "REMOVED", false);
    insert("removed-before-tracking", "REMOVED", true);
    insert("sold", "SOLD_CONFIRMED", false);
    insert("sold-before-tracking", "SOLD_CONFIRMED", true);

    copy("V12__listing_event.sql");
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
    try (InputStream in = V12MigrationIT.class.getResourceAsStream("/db/migration/" + name)) {
      Files.copy(in, migrations.resolve(name));
    }
  }

  static void insert(String id, String status, Boolean beforeTracking) {
    boolean gone = beforeTracking != null;
    jdbc.sql(
            """
            insert into listing (source, external_id, url, partition_key, property_type, status,
              first_seen_at, last_seen_at, removed_at, removal_evidence, sold_before_tracking)
            values ('idnes', :id, 'https://example.test/' || :id, 'SALE/FLAT/MSK', 'FLAT', :status,
              timestamptz '2026-12-01 12:00 Europe/Prague', timestamptz '2026-12-02 12:00 Europe/Prague',
              case when :gone then timestamptz '2026-12-05 12:00 Europe/Prague' end,
              case when :gone then 'idnes_inactive_page' end, coalesce(:before, false))
            """)
        .param("id", id)
        .param("status", status)
        .param("gone", gone)
        .param("before", beforeTracking)
        .update();
  }

  @Test
  void removalsAndSalesBecomeApproximateEventsAtTheirRemovalDate() {
    List<String> rows =
        jdbc.sql(
                """
                select l.external_id || ' ' || e.kind || ' ' || e.approximate || ' '
                  || (e.occurred_at = l.removed_at) || ' ' || coalesce(e.new_value, '-')
                from listing_event e join listing l on l.id = e.listing_id order by 1
                """)
            .query(String.class)
            .list();

    assertThat(rows)
        .containsExactly(
            "removed REMOVED true true idnes_inactive_page",
            "sold SOLD_CONFIRMED true true idnes_inactive_page");
  }

  @Test
  void aListingStoredAfterwardsHasNoEventAndDeletingItDeletesItsEvents() {
    insert("later", "ACTIVE", null);
    long id =
        jdbc.sql("select id from listing where external_id = 'later'").query(Long.class).single();
    jdbc.sql(
            "insert into listing_event (listing_id, occurred_at, kind) values (:id, now(), 'RESERVED')")
        .param("id", id)
        .update();
    assertThat(count(id)).isEqualTo(1);

    jdbc.sql("delete from listing where id = :id").param("id", id).update();

    assertThat(count(id)).isZero();
  }

  @Test
  void anUnknownKindIsRejected() {
    long id =
        jdbc.sql("select id from listing where external_id = 'active'").query(Long.class).single();
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            jdbc.sql(
                    "insert into listing_event (listing_id, occurred_at, kind)"
                        + " values (:id, now(), 'MISSING')")
                .param("id", id)
                .update())
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  }

  static long count(long listingId) {
    return jdbc.sql("select count(*) from listing_event where listing_id = :id")
        .param("id", listingId)
        .query(Long.class)
        .single();
  }
}
