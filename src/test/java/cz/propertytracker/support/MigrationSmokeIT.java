package cz.propertytracker.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/** Flyway V1 applies on PostGIS through Spring Boot (proves the Flyway starter is wired). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(PostgisTestConfiguration.class)
class MigrationSmokeIT {

  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate tx;

  @Test
  void flywayAppliedV1() {
    Boolean success =
        jdbc.sql("select success from flyway_schema_history where version = '1'")
            .query(Boolean.class)
            .single();
    assertThat(success).isTrue();
  }

  @Test
  void postgisIsAvailable() {
    String version = jdbc.sql("select postgis_full_version()").query(String.class).single();
    assertThat(version).contains("POSTGIS=");
  }

  @Test
  void v1TablesExist() {
    List<String> tables =
        jdbc.sql(
                """
                select table_name from information_schema.tables
                where table_schema = 'public' and table_type = 'BASE TABLE'
                """)
            .query(String.class)
            .list();
    assertThat(tables)
        .contains(
            "crawl_run",
            "listing",
            "listing_price",
            "listing_detail",
            "watchlist",
            "interest_profile");
  }

  @Test
  void listingRoundTripWithLocationAndPrice() {
    tx.executeWithoutResult(status -> {
      OffsetDateTime now = OffsetDateTime.parse("2026-12-10T10:00:00Z");
      long id =
          jdbc.sql(
                  """
                  insert into listing (source, external_id, url, partition_key, property_type,
                                       disposition, location, price_czk, first_seen_at,
                                       last_seen_at)
                  values ('smoke', 'x1', 'https://example.invalid/x1', 'SALE/FLAT/MSK', 'FLAT',
                          '2+kk', ST_MakePoint(18.2625, 49.8209)::geography, 4510000,
                          :now, :now)
                  returning id
                  """)
              .param("now", now)
              .query(Long.class)
              .single();
      jdbc.sql(
              "insert into listing_price (listing_id, observed_at, price_czk,"
                  + " price_on_request) values (:id, :now, 4510000, false)")
          .param("id", id)
          .param("now", now)
          .update();
      Double lat =
          jdbc.sql("select ST_Y(location::geometry) from listing where id = :id")
              .param("id", id)
              .query(Double.class)
              .single();
      assertThat(lat).isEqualTo(49.8209);
      status.setRollbackOnly();
    });
  }

  @Test
  void checkConstraintsRejectNonCanonicalValues() {
    assertThatThrownBy(() ->
            jdbc.sql(
                    """
                    insert into listing (source, external_id, url, property_type, disposition,
                                         first_seen_at, last_seen_at)
                    values ('smoke', 'x2', 'u', 'FLAT', '2kk', now(), now())
                    """)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() ->
            jdbc.sql(
                    """
                    insert into crawl_run (source, partition, kind, started_at)
                    values ('smoke', null, 'FULL', now())
                    """)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }
}
