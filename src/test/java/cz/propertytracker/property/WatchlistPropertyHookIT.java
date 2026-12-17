package cz.propertytracker.property;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.TestSrealityAdapter;
import cz.propertytracker.watchlist.WatchedListing;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import cz.propertytracker.watchlist.WatchlistService;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The watchlist add path matches the added listing to a property (no request: sreality is off). */
@WatchlistIntegrationTest
class WatchlistPropertyHookIT {

  static final String SREALITY_URL =
      "https://www.sreality.cz/detail/prodej/byt/3+1/ostrava-zabreh-zahradni/9000000006";

  @Autowired JdbcClient jdbc;
  @Autowired WatchlistService watchlist;
  @Autowired SourceRegistry registry;

  @BeforeEach
  void clean() {
    new TestListings(jdbc).truncate();
    jdbc.sql("delete from property").update();
    if (registry.find("sreality").orElseThrow() instanceof TestSrealityAdapter s) {
      s.reset();
    }
  }

  @Test
  void anAddedListingGetsAProperty() {
    WatchedListing added = watchlist.add(SREALITY_URL, null, null);
    Map<String, Object> row =
        jdbc.sql(
                """
                select l.property_id, pm.property_id as matched, pm.rule
                from listing l join property_match pm on pm.listing_id = l.id
                where l.id = :id
                """)
            .param("id", added.listingId())
            .query()
            .singleRow();
    assertThat(row.get("property_id")).isNotNull().isEqualTo(row.get("matched"));
    assertThat(row).containsEntry("rule", "ANCHOR");
    assertThat(
            jdbc.sql("select count(*) from v_property where property_id = :p")
                .param("p", row.get("property_id"))
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }
}
