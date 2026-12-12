package cz.propertytracker.source.bazos;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code R__40_seller.sql}: {@code v_bazos_seller_stats}, applied by Flyway on PostGIS. */
@CrawlIntegrationTest
class BazosSellerViewIT {

  @Autowired JdbcClient jdbc;

  @BeforeEach
  void clean() {
    jdbc.sql("delete from listing where external_id like 'r40-%'").update();
  }

  void listing(
      String source,
      String id,
      String type,
      String status,
      String region,
      String hash,
      String kind,
      String agency) {
    jdbc.sql(
            """
            insert into listing (source, external_id, url, partition_key, property_type, status,
              region, seller_group_hash, seller_kind, agency_name, first_seen_at, last_seen_at,
              missing_since, removed_at, removal_evidence)
            values (:source, :id, 'https://example.test/' || :id, 'SALE/' || :type || '/MSK', :type,
              :status, :region, :hash, :kind, :agency, '2026-11-01T10:00:00Z',
              '2026-12-09T10:00:00Z',
              case when :status = 'MISSING' then timestamptz '2026-12-09T12:00:00Z' end,
              case when :status = 'REMOVED' then timestamptz '2026-12-09T12:00:00Z' end,
              case when :status = 'REMOVED' then 'http_410' end)
            """)
        .param("source", source)
        .param("id", "r40-" + id)
        .param("type", type)
        .param("status", status)
        .param("region", region)
        .param("hash", hash)
        .param("kind", kind)
        .param("agency", agency)
        .update();
  }

  Map<String, Map<String, Object>> stats() {
    return jdbc
        .sql("select * from v_bazos_seller_stats where seller_group_hash like 'g-%'")
        .query()
        .listOfRows()
        .stream()
        .collect(Collectors.toMap(r -> (String) r.get("seller_group_hash"), r -> r));
  }

  @Test
  void activeMskListingsPerSellerGroupWithTheInferredKind() {
    // three active ads of one phone: an agency, whatever the ads said
    listing("bazos", "a1", "FLAT", "ACTIVE", "MSK", "g-agency", "UNKNOWN", null);
    listing("bazos", "a2", "FLAT", "ACTIVE", "MSK", "g-agency", "PRIVATE", null);
    listing("bazos", "a3", "HOUSE", "ACTIVE", "MSK", "g-agency", "UNKNOWN", null);
    listing("bazos", "a4", "HOUSE", "REMOVED", "MSK", "g-agency", "UNKNOWN", null);
    // one active ad that said "bez RK"; the MISSING one does not count
    listing("bazos", "p1", "FLAT", "ACTIVE", "MSK", "g-private", "PRIVATE", null);
    listing("bazos", "p2", "FLAT", "MISSING", "MSK", "g-private", "AGENCY", null);
    // two ads, one classified AGENCY with a company name
    listing("bazos", "d1", "FLAT", "ACTIVE", "MSK", "g-declared", "AGENCY", "XY REALITY s.r.o.");
    listing("bazos", "d2", "HOUSE", "ACTIVE", "MSK", "g-declared", "UNKNOWN", null);
    listing("bazos", "u1", "HOUSE", "ACTIVE", "MSK", "g-unknown", "UNKNOWN", null);
    // not counted: another source, outside MSK, without a group
    listing("idnes", "i1", "FLAT", "ACTIVE", "MSK", "g-idnes", "AGENCY", null);
    listing("bazos", "o1", "FLAT", "ACTIVE", null, "g-outside", "AGENCY", null);
    listing("bazos", "n1", "FLAT", "ACTIVE", "MSK", null, "AGENCY", null);

    Map<String, Map<String, Object>> s = stats();

    assertThat(s.keySet())
        .containsExactlyInAnyOrder("g-agency", "g-private", "g-declared", "g-unknown");
    Map<String, Object> agency = s.get("g-agency");
    assertThat(agency.get("active_listings")).isEqualTo(3);
    assertThat(agency.get("active_flats")).isEqualTo(2);
    assertThat(agency.get("active_houses")).isEqualTo(1);
    assertThat(agency.get("declared_private")).isEqualTo(1);
    assertThat(agency.get("inferred_kind")).isEqualTo("AGENCY");
    assertThat(agency.get("inferred_evidence")).isEqualTo("ad_count");
    Map<String, Object> priv = s.get("g-private");
    assertThat(priv.get("active_listings")).isEqualTo(1);
    assertThat(priv.get("inferred_kind")).isEqualTo("PRIVATE");
    assertThat(priv.get("inferred_evidence")).isEqualTo("declared");
    Map<String, Object> declared = s.get("g-declared");
    assertThat(declared.get("active_listings")).isEqualTo(2);
    assertThat(declared.get("declared_agency")).isEqualTo(1);
    assertThat(declared.get("inferred_kind")).isEqualTo("AGENCY");
    assertThat(declared.get("inferred_evidence")).isEqualTo("declared");
    assertThat(declared.get("agency_name")).isEqualTo("XY REALITY s.r.o.");
    Map<String, Object> unknown = s.get("g-unknown");
    assertThat(unknown.get("inferred_kind")).isEqualTo("UNKNOWN");
    assertThat(unknown.get("inferred_evidence")).isNull();
  }

  @Test
  void theViewSelectsOnlyFromTablesAndNamesNoRole() {
    List<Map<String, Object>> used =
        jdbc.sql(
                """
                select u.table_name, t.table_type
                from information_schema.view_table_usage u
                join information_schema.tables t
                  on t.table_schema = u.table_schema and t.table_name = u.table_name
                where u.view_name = 'v_bazos_seller_stats'
                """)
            .query()
            .listOfRows();
    assertThat(used).extracting(u -> u.get("table_name")).containsExactly("listing");
    assertThat(used).allSatisfy(u -> assertThat(u.get("table_type")).isEqualTo("BASE TABLE"));
    String definition =
        jdbc.sql("select definition from pg_views where viewname = 'v_bazos_seller_stats'")
            .query(String.class)
            .single();
    assertThat(definition).doesNotContain("tracker_ro");
    assertThat(
            jdbc.sql(
                    "select count(*) from flyway_schema_history"
                        + " where script = 'R__40_seller.sql' and success")
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }
}
