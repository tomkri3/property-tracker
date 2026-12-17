package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import cz.propertytracker.bargain.BargainFixtures;
import cz.propertytracker.bargain.BargainFixtures.Seeded;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Building plots (LAND): the interest set (building plots and plots of unknown kind, never another
 * kind), the bargain bands, and every web page that offers a type.
 */
@WatchlistIntegrationTest
class LandUseIT {

  @Autowired WebApplicationContext context;
  @Autowired JdbcClient jdbc;

  MockMvc mvc;
  BargainFixtures fx;

  @BeforeEach
  void seed() {
    mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    fx = new BargainFixtures(jdbc, new TestListings(jdbc));
    fx.reset();
  }

  MvcResult page(String path, String... params) throws Exception {
    var req = get(path).with(user("test-user"));
    for (int i = 0; i < params.length; i += 2) {
      req = req.param(params[i], params[i + 1]);
    }
    MvcResult r = mvc.perform(req).andReturn();
    assertThat(r.getResponse().getStatus()).as(path).isEqualTo(200);
    return r;
  }

  String html(String path, String... params) throws Exception {
    return page(path, params).getResponse().getContentAsString();
  }

  Map<String, Object> bargain(long propertyId) {
    List<Map<String, Object>> rows =
        jdbc.sql("select * from v_bargain where property_id = :id")
            .param("id", propertyId)
            .query()
            .listOfRows();
    return rows.isEmpty() ? null : rows.getFirst();
  }

  List<String> flags(long listingId) {
    return jdbc.sql("select flags from v_interest_listings where listing_id = :id")
        .param("id", listingId)
        .query((rs, n) -> List.of((String[]) rs.getArray(1).getArray()))
        .optional()
        .orElse(null);
  }

  // --- interest ---------------------------------------------------------------------------------

  @Test
  void interestTakesBuildingPlotsAndUnknownKindsButNotOtherLand() {
    Seeded building = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "stavebni");
    Seeded unknown = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, null);
    Seeded other = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "ostatni");
    Seeded dear = fx.plot("Ostrava", "Ostrava-město", 2_500_000, 900, "stavebni");

    assertThat(flags(building.listingId())).isEmpty();
    assertThat(flags(unknown.listingId())).containsExactly("KIND_UNKNOWN");
    assertThat(flags(other.listingId())).isNull();
    assertThat(flags(dear.listingId())).as("above INTEREST_LAND_MAX_PRICE_CZK").isNotNull();
  }

  @Test
  void aPlotBelowTheMinimumPriceIsNotOfInterestButUnknownPricesStay() {
    jdbc.sql("update interest_profile set min_price_czk = 1200000 where property_type = 'LAND'")
        .update();
    Seeded cheap = fx.plot("Ostrava", "Ostrava-město", 1_100_000, 900, "stavebni");
    Seeded atMin = fx.plot("Ostrava", "Ostrava-město", 1_200_000, 900, "stavebni");
    Seeded fine = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "stavebni");
    Seeded unknown = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "stavebni");
    jdbc.sql("update listing set price_czk = null where id = :id")
        .param("id", unknown.listingId())
        .update();

    assertThat(flags(cheap.listingId())).as("below the minimum").isNull();
    assertThat(flags(atMin.listingId())).as("at the minimum").isNotNull();
    assertThat(flags(fine.listingId())).isNotNull();
    assertThat(flags(unknown.listingId())).as("unknown price").isNotNull();
    assertThat(interestProperties(cheap.propertyId())).isZero();
    assertThat(interestProperties(atMin.propertyId())).isEqualTo(1L);
  }

  long interestProperties(long propertyId) {
    return jdbc.sql("select count(*) from v_interest_properties where property_id = :p")
        .param("p", propertyId)
        .query(Long.class)
        .single();
  }

  @Test
  void aPlotWithoutLandAreaIsFlaggedLandUnknownAndNeverAreaUnknown() {
    fx.reset();
    jdbc.sql("update interest_profile set max_price_czk = 2000000 where property_type = 'LAND'")
        .update();
    Seeded p = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "stavebni");
    jdbc.sql("update listing set land_area_m2 = null where id = :id")
        .param("id", p.listingId())
        .update();
    assertThat(flags(p.listingId())).containsExactly("LAND_UNKNOWN");
    // the cut-off for plots is its own: 2,500,000 is over it, while a house of that price is not
    Seeded dear = fx.plot("Ostrava", "Ostrava-město", 2_500_000, 900, "stavebni");
    jdbc.sql("update interest_profile set max_price_czk = 2000000 where property_type = 'LAND'")
        .update();
    assertThat(flags(dear.listingId())).isNull();
  }

  @Test
  void aPlotOfUnknownKindIsInTheInterestPropertiesAndTheNewInbox() throws Exception {
    Seeded unknown = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, null);
    assertThat(flags(unknown.listingId())).containsExactly("KIND_UNKNOWN");
    assertThat(
            jdbc.sql("select count(*) from v_interest_properties where property_id = :p")
                .param("p", unknown.propertyId())
                .query(Long.class)
                .single())
        .isEqualTo(1L);
    assertThat(html("/new", "type", "LAND")).contains("/property/" + unknown.propertyId());
  }

  @Test
  void aPropertyWithAnOtherKindListingIsNotOfInterest() {
    Seeded building = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "stavebni");
    Seeded other = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "ostatni");
    jdbc.sql("update listing set property_id = :p where id = :l")
        .param("p", building.propertyId())
        .param("l", other.listingId())
        .update();
    assertThat(
            jdbc.sql("select count(*) from v_interest_properties where property_id = :p")
                .param("p", building.propertyId())
                .query(Long.class)
                .single())
        .isZero();
    assertThat(
            jdbc.sql("select count(*) from v_property where property_id = :p")
                .param("p", building.propertyId())
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void interestPropertiesLeaveOutOtherLand() {
    Seeded building = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "stavebni");
    Seeded other = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "ostatni");
    List<Long> ids =
        jdbc.sql("select property_id from v_interest_properties where property_type = 'LAND'")
            .query(Long.class)
            .list();
    assertThat(ids).containsExactly(building.propertyId()).doesNotContain(other.propertyId());
    assertThat(
            jdbc.sql("select price_per_m2 from v_interest_listings where listing_id = :id")
                .param("id", building.listingId())
                .query(Long.class)
                .single())
        .isEqualTo(1667L);
  }

  // --- bargains ---------------------------------------------------------------------------------

  @Test
  void plotsAreComparedWithinASizeBandByLandAreaPrice() {
    // five plots of the same band at 1,000 Kč/m2 (800 m2), one at 700 Kč/m2
    for (int i = 0; i < 5; i++) {
      fx.plot("Ostrava", "Ostrava-město", 800_000, 800);
    }
    Seeded cheap = fx.plot("Ostrava", "Ostrava-město", 560_000, 800);
    // a big plot at the same price per m2 is another band: no comparables
    Seeded big = fx.plot("Ostrava", "Ostrava-město", 1_000_000, 4_000);

    Map<String, Object> row = bargain(cheap.propertyId());
    assertThat(row).isNotNull();
    assertThat(row.get("comparable_class")).isEqualTo("LAND");
    assertThat(row.get("comparable_scope")).isEqualTo("town");
    assertThat(row.get("comparable_count")).isEqualTo(5);
    assertThat(row.get("price_per_m2")).hasToString("700");
    assertThat(row.get("median_price_per_m2")).hasToString("1000");
    assertThat(row.get("land_area_m2")).hasToString("800.00");
    assertThat(bargain(big.propertyId())).isNull();
  }

  @Test
  void plotsAreNeverComparedWithTheDistrict() {
    // five plots of another town of the district: no town comparables for the cheap one
    for (int i = 0; i < 5; i++) {
      fx.plot("Ostrava", "Ostrava-město", 800_000, 800);
    }
    Seeded village = fx.plot("Poruba", "Ostrava-město", 400_000, 800);
    assertThat(bargain(village.propertyId())).isNull();
    // the same, but a flat of the same shape still falls back to its district
    for (int i = 0; i < 5; i++) {
      fx.flat("Ostrava", "Ostrava-město", "2+kk", 5_000_000);
    }
    Seeded flat = fx.flat("Poruba", "Ostrava-město", "2+kk", 2_000_000);
    assertThat(bargain(flat.propertyId()).get("comparable_scope")).isEqualTo("district");
  }

  @Test
  void aPlotWithAPriceDropIsABargainWithoutComparables() {
    Seeded p = fx.plot("Poruba", "Ostrava-město", 900_000, 800);
    jdbc.sql(
            "insert into listing_price (listing_id, observed_at, price_czk, price_on_request)"
                + " values (:id, now() - interval '10 days', 1000000, false),"
                + " (:id, now() - interval '1 day', 900000, false)")
        .param("id", p.listingId())
        .update();
    Map<String, Object> row = bargain(p.propertyId());
    assertThat(row).isNotNull();
    assertThat(row.get("bargain_kind")).isEqualTo("price_drop");
    assertThat(row.get("comparable_scope")).isNull();
  }

  @Test
  void theBandsStartAtOneTwoAndThreeAndAHalfThousandSquareMetres() {
    for (int area : new int[] {999, 1000, 1999, 2000, 3499, 3500}) {
      for (int i = 0; i < 5; i++) {
        fx.plot("Ostrava", "Ostrava-město", area * 1000L, area);
      }
    }
    // the cheap ones are only compared with the plots of their own band
    Seeded lowA = fx.plot("Ostrava", "Ostrava-město", 500L * 999, 999);
    Seeded highB = fx.plot("Ostrava", "Ostrava-město", 500L * 1999, 1999);
    Seeded lowC = fx.plot("Ostrava", "Ostrava-město", 1_000L * 3499, 3499);
    Seeded highD = fx.plot("Ostrava", "Ostrava-město", 500L * 3500, 3500);
    assertThat(bargain(lowA.propertyId()).get("comparable_count")).isEqualTo(5);
    // 1000 and 1999 m2 share a band, 2000 and 3499 m2 share the next, 3500 m2 starts the last
    assertThat(bargain(highB.propertyId()).get("comparable_count")).isEqualTo(10);
    assertThat(bargain(highD.propertyId()).get("comparable_count")).isEqualTo(5);
    assertThat(lowC).isNotNull();
  }

  @Test
  void otherAndUnknownKindsAreNoBargainsAndNoComparables() {
    for (int i = 0; i < 5; i++) {
      fx.plot("Ostrava", "Ostrava-město", 800_000, 800);
    }
    Seeded other = fx.plot("Ostrava", "Ostrava-město", 100_000, 800, "ostatni");
    Seeded unknown = fx.plot("Ostrava", "Ostrava-město", 100_000, 800, null);
    Seeded cheap = fx.plot("Ostrava", "Ostrava-město", 500_000, 800);

    assertThat(bargain(other.propertyId())).isNull();
    assertThat(bargain(unknown.propertyId())).isNull();
    assertThat(bargain(cheap.propertyId()).get("comparable_count")).isEqualTo(5);
  }

  @Test
  void aPlotHasNoPriceFloorAndRedFlagsStillApply() {
    for (int i = 0; i < 5; i++) {
      fx.plot("Ostrava", "Ostrava-město", 80_000, 800);
    }
    Seeded cheap = fx.plot("Ostrava", "Ostrava-město", 40_000, 800);
    assertThat(bargain(cheap.propertyId())).isNotNull();
    jdbc.sql("update listing set title = 'Prodej pozemku, dražba' where id = :id")
        .param("id", cheap.listingId())
        .update();
    assertThat(bargain(cheap.propertyId()).get("flagged")).isEqualTo(true);
  }

  // --- pages ------------------------------------------------------------------------------------

  @Test
  void everyPageThatOffersATypeOffersAndShowsPlots() throws Exception {
    Seeded p = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900);
    fx.flat("Ostrava", "Ostrava-město", "2+kk", 3_000_000);
    for (String path : List.of("/new", "/changes", "/bargains", "/")) {
      assertThat(html(path)).as(path).contains("value=\"LAND\"");
    }
    String newPage = html("/new", "type", "LAND");
    assertThat(newPage).contains("/property/" + p.propertyId()).contains("Building plot");
    assertThat(newPage).contains("plot 900");
    assertThat(newPage).doesNotContain("2+kk");
    String props = html("/", "type", "LAND");
    assertThat(props).contains("/property/" + p.propertyId()).contains("Building plot");
    assertThat(props).contains("plot 900");
    assertThat(html("/bargains", "type", "LAND")).contains("Building plots");
    assertThat(html("/changes", "type", "LAND")).isNotNull();
  }

  @Test
  void aPlotPageShowsAreaAndKindAndNoFloors() throws Exception {
    Seeded building = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "stavebni");
    Seeded unknown = fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, null);
    String b = html("/property/" + building.propertyId());
    assertThat(b).contains("Building plot").contains("building plot").contains("Plot area");
    assertThat(b).doesNotContain("<th>Floor</th>").doesNotContain("Top floor");
    String u = html("/property/" + unknown.propertyId());
    assertThat(u).contains("kind unknown");
  }

  @Test
  void anIdThatDoesNotExistGivesAFriendlyPageNotABareError() throws Exception {
    MvcResult r = mvc.perform(get("/property/987654321").with(user("test-user"))).andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(404);
    assertThat(r.getResponse().getContentAsString())
        .contains("merged")
        .contains("href=\"/\"")
        .contains("href=\"/new\"");
  }

  @Test
  void aPropertyOfNoSaleListingsStillHasAPage() throws Exception {
    Seeded rental =
        fx.seed("rental", "title", "Pronájem bytu 2+kk Ostrava", "last_detail_status", "NOT_SALE");
    String body = html("/property/" + rental.propertyId());
    assertThat(body)
        .contains("Not tracked: not a sale listing, or no longer watched")
        .contains("Pronájem bytu");
  }

  @Test
  void everyPropertyIdOfTheReportingViewResolvesToAPage() throws Exception {
    fx.flat("Ostrava", "Ostrava-město", "2+kk", 3_000_000);
    fx.house("Ostrava", "Ostrava-město", 4_000_000);
    fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900);
    fx.plot("Ostrava", "Ostrava-město", 1_500_000, 900, "ostatni");
    fx.seed("rental", "title", "Pronájem bytu", "last_detail_status", "NOT_SALE");
    fx.seed(
        "gone",
        "status",
        "REMOVED",
        "removed_at",
        "2026-12-03T10:00:00Z",
        "removal_evidence",
        "idnes_inactive_page");
    List<Long> ids =
        jdbc.sql("select distinct property_id from v_rpt_listings where property_id is not null")
            .query(Long.class)
            .list();
    assertThat(ids).hasSizeGreaterThanOrEqualTo(6);
    for (Long id : ids) {
      assertThat(html("/property/" + id)).as("property " + id).isNotEmpty();
    }
  }

  @Test
  void noMetabaseLinkWithoutTheKey() throws Exception {
    assertThat(html("/new")).doesNotContain("Metabase");
    assertThat(html("/")).doesNotContain("Metabase");
  }
}
