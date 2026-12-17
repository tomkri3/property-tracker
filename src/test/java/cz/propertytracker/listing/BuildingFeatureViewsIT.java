package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.interest.FrozenViewColumns;
import cz.propertytracker.interest.InterestProfileSeeder;
import cz.propertytracker.watchlist.TestListings;
import java.sql.Array;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * FEAT: the building features end {@code v_interest_listings}, {@code v_watchlist} and {@code
 * v_rpt_listings} (in that order, after their existing columns) and come straight from {@code
 * listing}; the views still read only tables.
 */
@CrawlIntegrationTest
class BuildingFeatureViewsIT {

  @Autowired JdbcClient jdbc;
  @Autowired InterestProfileSeeder interestProfiles;
  TestListings db;

  @BeforeEach
  void clean() {
    db = new TestListings(jdbc);
    db.truncate();
    interestProfiles.seed();
  }

  @AfterEach
  void restore() {
    interestProfiles.seed();
  }

  @ParameterizedTest
  @ValueSource(strings = {"v_interest_listings", "v_watchlist", "v_rpt_listings"})
  void theFeaturesEndTheViewAndComeFromTheListing(String view) throws SQLException {
    // P2-A (V7) appended property_id and relisted after everything else
    List<String> columns = FrozenViewColumns.withoutProperty(FrozenViewColumns.actual(jdbc, view));
    if (view.equals("v_rpt_listings")) {
      // FIX-B (V4) appended sold_before_tracking after the features
      assertThat(columns.getLast()).isEqualTo("sold_before_tracking boolean");
      columns = columns.subList(0, columns.size() - 1);
    }
    int n = columns.size();
    assertThat(columns.subList(n - FrozenViewColumns.FEATURES.size(), n))
        .isEqualTo(FrozenViewColumns.FEATURES);

    long id = db.listing("feat", "price_czk", 4_000_000L);
    db.watch(id, true, null);
    jdbc.sql(
            """
            update listing set heating = '{GAS,SOLID_FUEL}', heating_raw = 'ústřední - plynové',
              heating_evidence = 'field', insulation = 'YES', insulation_evidence = 'text',
              reconstructed = 'YES', reconstruction_year = 2019, reconstruction_evidence = 'field',
              building_condition = 'AFTER_RECONSTRUCTION',
              building_condition_raw = 'po rekonstrukci', energy_class = 'C',
              energy_class_evidence = 'field'
            where id = :id
            """)
        .param("id", id)
        .update();

    Map<String, Object> r =
        jdbc.sql("select * from " + view + " where listing_id = :id")
            .param("id", id)
            .query()
            .singleRow();
    assertThat(List.of((String[]) ((Array) r.get("heating")).getArray()))
        .containsExactly("GAS", "SOLID_FUEL");
    assertThat(r)
        .containsEntry("heating_raw", "ústřední - plynové")
        .containsEntry("insulation", "YES")
        .containsEntry("reconstructed", "YES")
        .containsEntry("reconstruction_year", 2019)
        .containsEntry("building_condition", "AFTER_RECONSTRUCTION")
        .containsEntry("energy_class", "C");

    List<String> sources =
        jdbc.sql(
                """
                select distinct t.table_type
                from information_schema.view_table_usage u
                join information_schema.tables t
                  on t.table_schema = u.table_schema and t.table_name = u.table_name
                where u.view_schema = current_schema() and u.view_name = :view
                """)
            .param("view", view)
            .query(String.class)
            .list();
    assertThat(sources).containsExactly("BASE TABLE");
  }
}
