package cz.propertytracker.web;

import static cz.propertytracker.web.WebFixtures.T0;
import static cz.propertytracker.web.WebFixtures.T1;
import static cz.propertytracker.web.WebFixtures.T2;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.WireMockServer;
import cz.propertytracker.support.WireMockSupport;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * {@code /} and {@code /property/{id}} on seeded properties of the stub views: every filter, the
 * sorts, paging, the htmx fragment, escaping, the chart, the map and watch / unwatch.
 */
@WebUiTest
class PropertiesPageIT {

  static final String XSS = "<script>alert('x')</script><img src=x onerror=alert(1)>";

  @Autowired MockMvc mvc;
  @Autowired JdbcClient jdbc;
  WebFixtures db;

  @BeforeEach
  void clean() {
    db = new WebFixtures(jdbc);
    db.truncate();
  }

  MvcResult page(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(request.with(user("test-user"))).andExpect(status().isOk()).andReturn();
  }

  @SuppressWarnings("unchecked")
  List<Long> ids(String... params) throws Exception {
    MockHttpServletRequestBuilder r = get("/");
    for (int i = 0; i < params.length; i += 2) {
      r.param(params[i], params[i + 1]);
    }
    ResultPage<PropertyRow> p =
        (ResultPage<PropertyRow>) page(r).getModelAndView().getModel().get("page");
    return p.rows().stream().map(PropertyRow::propertyId).toList();
  }

  @Nested
  class Filters {

    @BeforeEach
    void seed() {
      // 1 flat Ostrava, top floor, gas, insulated, B, idnes, 4.9M, 70 m²
      db.property(1)
          .set("top_floor", "YES")
          .set("heating", new String[] {"GAS"})
          .set("insulation", "YES")
          .set("reconstructed", "YES")
          .set("reconstruction_year", 2019)
          .set("energy_class", "B")
          .set("best_price_czk", 4_900_000L)
          .set("first_seen_at", T0)
          .insert();
      // 2 flat Frýdek-Místek, not top floor, district heating, 2+kk, bazos, 3.2M, 40 m²
      db.property(2)
          .set("disposition", "2+kk")
          .set("usable_area_m2", 40)
          .set("city", "Frýdek-Místek")
          .set("district", "Frýdek-Místek")
          .set("top_floor", "NO")
          .set("heating", new String[] {"DISTRICT"})
          .set("insulation", "NO")
          .set("reconstructed", "NO")
          .set("energy_class", "G")
          .set("sources", new String[] {"bazos"})
          .set("best_price_czk", 3_200_000L)
          .set("first_seen_at", T1)
          .insert();
      // 3 house Čeladná (district Frýdek-Místek), heat pump + solid fuel, two sources, 6.5M
      db.property(3)
          .set("property_type", "HOUSE")
          .set("disposition", null)
          .set("usable_area_m2", 120)
          .set("land_area_m2", 800)
          .set("city", "Čeladná")
          .set("district", "Frýdek-Místek")
          .set("heating", new String[] {"HEAT_PUMP", "SOLID_FUEL"})
          .set("energy_class", "C")
          .set("sources", new String[] {"idnes", "remax"})
          .set("listing_count", 2)
          .set("best_price_czk", 6_500_000L)
          .set("first_seen_at", T2)
          .insert();
      // 4 flat with unknown floor and features, price on request, Ostrava-Poruba
      db.property(4)
          .set("city", "Ostrava")
          .set("district", "Ostrava-město")
          .set("best_price_czk", null)
          .set("max_price_czk", null)
          .set("price_on_request", true)
          .set("first_seen_at", T0.plus(Duration.ofHours(1)))
          .insert();
      // 5 flat above the interest maximum, only in "all"
      db.property(5)
          .set("best_price_czk", 8_000_000L)
          .set("in_interest", false)
          .set("top_floor", "YES")
          .insert();
      // 6 removed flat, only with includeRemoved
      db.property(6).set("status", "REMOVED").set("best_price_czk", 4_000_000L).insert();
    }

    @Test
    void defaultsToTheInterestPropertiesNewestFirstWithTheProfilesMaximum() throws Exception {
      MvcResult r = page(get("/"));
      PropertyFilter f = (PropertyFilter) r.getModelAndView().getModel().get("filter");
      assertThat(f.scope()).isEqualTo("interest");
      assertThat(f.maxPrice()).isEqualTo(7_000_000L); // INTEREST_*_MAX_PRICE_CZK defaults
      assertThat(ids()).containsExactly(3L, 2L, 4L, 1L);
    }

    @Test
    void theAllToggleShowsEveryActiveProperty() throws Exception {
      assertThat(ids("scope", "all")).containsExactly(3L, 2L, 4L, 1L); // max 7M still applies
      assertThat(ids("scope", "all", "maxPrice", "")).containsExactlyInAnyOrder(1L, 2L, 3L, 4L, 5L);
      assertThat(ids("scope", "all", "maxPrice", "", "includeRemoved", "true"))
          .containsExactlyInAnyOrder(1L, 2L, 3L, 4L, 5L, 6L);
    }

    @Test
    void typeAndPricesKeepUnknownPrices() throws Exception {
      assertThat(ids("type", "HOUSE")).containsExactly(3L);
      assertThat(ids("type", "FLAT")).containsExactlyInAnyOrder(1L, 2L, 4L);
      assertThat(ids("minPrice", "4 010 000")).containsExactlyInAnyOrder(1L, 3L, 4L);
      assertThat(ids("maxPrice", "4900000")).containsExactlyInAnyOrder(1L, 2L, 4L);
      assertThat(ids("minPrice", "4010000", "maxPrice", "5000000"))
          .containsExactlyInAnyOrder(1L, 4L);
    }

    @Test
    void dispositionIsAnyOfTheChosen() throws Exception {
      assertThat(ids("disposition", "2+kk")).containsExactly(2L);
      assertThat(ids("disposition", "2+kk", "disposition", "3+1"))
          .containsExactlyInAnyOrder(1L, 2L, 4L);
    }

    @Test
    void placeMatchesCityOrDistrictWithoutAccentsOrCase() throws Exception {
      assertThat(ids("place", "frydek")).containsExactlyInAnyOrder(2L, 3L);
      assertThat(ids("place", "CELADNA")).containsExactly(3L);
      assertThat(ids("place", "Čeladná")).containsExactly(3L);
      assertThat(ids("place", "ostrava-MĚSTO")).containsExactlyInAnyOrder(1L, 4L);
      assertThat(ids("place", "100%_")).isEmpty();
    }

    @Test
    void topFloorFiltersFlatsOnlyHousesPass() throws Exception {
      assertThat(ids("topFloor", "yes")).containsExactlyInAnyOrder(1L, 3L);
      assertThat(ids("topFloor", "notno")).containsExactlyInAnyOrder(1L, 3L, 4L);
    }

    @Test
    void heatingIsAnyOfTheChosen() throws Exception {
      assertThat(ids("heating", "GAS")).containsExactly(1L);
      assertThat(ids("heating", "SOLID_FUEL", "heating", "DISTRICT"))
          .containsExactlyInAnyOrder(2L, 3L);
    }

    @Test
    void insulationReconstructionAndEnergyClass() throws Exception {
      assertThat(ids("insulation", "YES")).containsExactly(1L);
      assertThat(ids("insulation", "NO")).containsExactly(2L);
      assertThat(ids("insulation", "UNKNOWN")).containsExactlyInAnyOrder(3L, 4L);
      assertThat(ids("reconstructed", "YES")).containsExactly(1L);
      assertThat(ids("energy", "B", "energy", "C")).containsExactlyInAnyOrder(1L, 3L);
    }

    @Test
    void sourceIsOneOfTheProperty() throws Exception {
      assertThat(ids("source", "remax")).containsExactly(3L);
      assertThat(ids("source", "idnes")).containsExactlyInAnyOrder(1L, 3L, 4L);
    }

    @Test
    void sortByPricePerSquareMetre() throws Exception {
      // 1: 70 000/m², 2: 80 000/m², 3: 54 167/m², 4: none
      assertThat(ids("sort", "ppm")).containsExactly(3L, 1L, 2L, 4L);
    }

    @Test
    void theRowShowsPriceAreaPlaceSourcesFeaturesAndLinks() throws Exception {
      long idnes = db.listing(3L).set("price_czk", 6_500_000L).insert();
      db.listing(3L)
          .set("source", "remax")
          .set("url", "javascript:alert(1)")
          .set("price_czk", 6_900_000L)
          .insert();
      String html = page(get("/").param("type", "HOUSE")).getResponse().getContentAsString();
      assertThat(html)
          .contains("6 500 000 Kč")
          .contains("120 m²")
          .contains("land 800 m²")
          .contains("Čeladná (Frýdek-Místek)")
          .contains("heating: heat pump, solid fuel")
          .contains("energy class C")
          .contains("2 listings")
          .contains("href=\"/property/3\"")
          .contains(
              "href=\"https://reality.idnes.cz/detail/prodej/byt/ostrava/ext1/\" target=\"_blank\""
                  + " rel=\"noopener noreferrer\"")
          .doesNotContain("javascript:");
      assertThat(idnes).isPositive();
    }
  }

  @Test
  void pagesOfFiftyAndTheHtmxFragment() throws Exception {
    for (long id = 1; id <= 120; id++) {
      db.property(id).set("first_seen_at", T0.plus(Duration.ofMinutes(id))).insert();
    }
    assertThat(ids()).hasSize(50).startsWith(120L, 119L);
    assertThat(ids("page", "3")).hasSize(20).endsWith(1L);
    assertThat(ids("page", "9")).isEmpty();

    MvcResult r = page(get("/").param("page", "2").header("HX-Request", "true"));
    String html = r.getResponse().getContentAsString();
    assertThat(html).doesNotContain("<html").doesNotContain("<form").contains("id=\"results\"");
    assertThat(html)
        .contains("page 2 of 3")
        .contains("hx-get=\"/?scope=interest&amp;maxPrice=7000000&amp;sort=newest&amp;page=3\"");
    assertThat(r.getResponse().getHeader("Vary")).contains("HX-Request");
    @SuppressWarnings("unchecked")
    ResultPage<PropertyRow> p =
        (ResultPage<PropertyRow>) r.getModelAndView().getModel().get("page");
    assertThat(p.total()).isEqualTo(120);
    assertThat(p.from()).isEqualTo(51);
    assertThat(p.to()).isEqualTo(100);

    // a history restore gets the whole page
    String restore =
        page(get("/").header("HX-Request", "true").header("HX-History-Restore-Request", "true"))
            .getResponse()
            .getContentAsString();
    assertThat(restore).contains("<html").contains("<form");
  }

  @Test
  void sortByTheBiggestPriceDropUsesThePriceHistory() throws Exception {
    db.property(1).set("best_price_czk", 4_500_000L).insert(); // from 5M: -10 %
    db.property(2).set("best_price_czk", 3_000_000L).insert(); // from 4M: -25 %
    db.property(3).set("best_price_czk", 6_000_000L).insert(); // never cheaper
    long a = db.listing(1L).set("price_czk", 4_500_000L).insert();
    db.price(a, T0, 5_000_000L);
    db.price(a, T1, 4_500_000L);
    long b = db.listing(2L).set("price_czk", 3_000_000L).insert();
    db.price(b, T0, 4_000_000L);
    db.price(b, T1, 3_000_000L);
    long c = db.listing(3L).set("price_czk", 6_000_000L).insert();
    db.price(c, T0, 6_000_000L);
    // two sites ask different prices, neither ever lowered its price: no drop
    db.property(4).set("best_price_czk", 4_000_000L).insert();
    long onSiteA = db.listing(4L).set("price_czk", 5_000_000L).insert();
    db.price(onSiteA, T0, 5_000_000L);
    long onSiteB = db.listing(4L).set("source", "bazos").set("price_czk", 4_000_000L).insert();
    db.price(onSiteB, T0, 4_000_000L);
    // an old removed listing asked more: no drop either
    db.property(5).set("best_price_czk", 3_000_000L).insert();
    long now5 = db.listing(5L).set("price_czk", 3_000_000L).insert();
    db.price(now5, T0, 3_000_000L);
    long old5 =
        db.listing(5L)
            .set("status", "REMOVED")
            .set("removed_at", T1)
            .set("price_czk", 9_000_000L)
            .insert();
    db.price(old5, T0, 9_000_000L);
    // the property ranks by its best active listing: a big drop on a removed listing does not
    // count, the active one's own 20 % does
    db.property(6).set("best_price_czk", 4_000_000L).insert();
    long a6 = db.listing(6L).set("price_czk", 4_000_000L).insert();
    db.price(a6, T0, 5_000_000L);
    db.price(a6, T1, 4_000_000L);
    long b6 = db.listing(6L).set("source", "bazos").set("price_czk", 4_200_000L).insert();
    db.price(b6, T0, 4_200_000L);
    long gone6 =
        db.listing(6L)
            .set("status", "REMOVED")
            .set("removed_at", T1)
            .set("price_czk", 1_000_000L)
            .insert();
    db.price(gone6, T0, 8_000_000L);
    db.price(gone6, T1, 1_000_000L);

    assertThat(ids("sort", "drop")).containsExactly(2L, 6L, 1L, 3L, 4L, 5L);
    String html = page(get("/").param("sort", "drop")).getResponse().getContentAsString();
    assertThat(html).contains("−25.0 %").contains("−20.0 %").contains("−10.0 %");
  }

  @Nested
  class PropertyPage {

    long cheap;
    long dear;

    @BeforeEach
    void seed() {
      db.property(7)
          .set("listing_count", 3)
          .set("active_listing_count", 2)
          .set("sources", new String[] {"idnes", "bazos"})
          .set("best_price_czk", 5_500_000L)
          .set("relisted", true)
          .set("top_floor", "YES")
          .set("heating", new String[] {"GAS", "CENTRAL"})
          .set("energy_class", "D")
          .insert();
      cheap =
          db.listing(7L)
              .set("external_id", "6b183270aaaa000000000001")
              .set(
                  "url",
                  "https://reality.idnes.cz/detail/prodej/byt/ukazka-01/6b183270aaaa000000000001/")
              .set("title", XSS)
              .set("price_czk", 5_500_000L)
              .set("floor_np", 5)
              .set("floors_total", 5)
              .set("reserved", true)
              .insert();
      db.price(cheap, T0, 6_000_000L);
      db.price(cheap, T1, 5_500_000L);
      dear =
          db.listing(7L)
              .set("source", "bazos")
              .set("url", "https://reality.bazos.cz/inzerat/123456/x.php")
              .set("title", "Prodej bytu 3+1, Ostrava")
              .set("price_czk", 5_900_000L)
              .insert();
      db.price(dear, T1, 5_900_000L);
      long gone =
          db.listing(7L)
              .set("status", "REMOVED")
              .set("removed_at", T1)
              .set("last_seen_at", T1)
              .set("removal_evidence", "http_404")
              .set("price_czk", 6_100_000L)
              .insert();
      db.price(gone, T0, 6_100_000L);
    }

    @Test
    void showsEveryListingWithOutboundLinksFlagsAndFeatures() throws Exception {
      String html = page(get("/property/7")).getResponse().getContentAsString();
      assertThat(html)
          .contains("5 500 000 Kč")
          .contains("relisted")
          .contains("reserved")
          .contains("3 listing(s), 2 active")
          .contains("floor 5 of 5")
          .contains("gas, central (fuel unknown)")
          .contains("page gone (404)")
          .contains(
              "href=\"https://reality.bazos.cz/inzerat/123456/x.php\" target=\"_blank\""
                  + " rel=\"noopener noreferrer\"")
          // the drop is measured on the one listing's own history: 6.0M -> 5.5M; the removed
          // listing's 6.1M and the other site's 5.9M are no drop
          .contains("−8.3 % from 6 000 000 Kč");
      assertThat(count(html, "rel=\"noopener noreferrer\"")).isGreaterThanOrEqualTo(3);
    }

    @Test
    void listingTextIsEscaped() throws Exception {
      String html = page(get("/property/7")).getResponse().getContentAsString();
      assertThat(html)
          .contains("&lt;script&gt;alert(")
          .contains("&lt;/script&gt;&lt;img src=x onerror=alert(1)&gt;")
          .doesNotContain("<script>alert")
          .doesNotContain("<img src=x");
    }

    @Test
    void theChartHasALineAndAPointPerObservedPrice() throws Exception {
      MvcResult r = page(get("/property/7"));
      PriceChart chart = (PriceChart) r.getModelAndView().getModel().get("chart");
      assertThat(chart.series()).hasSize(3);
      assertThat(chart.series().get(0).markers()).hasSize(2);
      String html = r.getResponse().getContentAsString();
      assertThat(html).contains("viewBox=\"0 0 640 240\"");
      for (PriceChart.Series s : chart.series()) {
        assertThat(html).contains("points=\"" + s.points() + "\"");
      }
      assertThat(count(html, "<polyline")).isEqualTo(3);
      assertThat(count(html, "<circle class=\"dot\"")).isEqualTo(4);
      assertThat(html).contains("<title>2026-12-01 · 6 000 000 Kč · idnes #");
      assertThat(html).contains("Price history table");
    }

    @Test
    void theMapGetsThePositionAndLeaflet() throws Exception {
      String html = page(get("/property/7")).getResponse().getContentAsString();
      assertThat(html)
          .contains("id=\"map\"")
          .contains("data-lat=\"49.835\"")
          .contains("data-lon=\"18.29\"")
          .contains("/vendor/leaflet-1.9.4/leaflet.js")
          .contains("/vendor/leaflet-1.9.4/leaflet.css")
          .contains("/js/property-map.js")
          .contains("OpenStreetMap contributors");
      assertThat(html).doesNotContain("<script>");
    }

    @Test
    void watchPicksTheCheapestActiveListingAndUnwatchEndsIt() throws Exception {
      WireMockServer wm = WebUiTestDatabase.wireMock();
      wm.resetAll();
      WireMockSupport.stubAllowAllRobots(wm);
      WireMockSupport.stubFixture(
          wm,
          "/detail/prodej/byt/ukazka-01/6b183270aaaa000000000001/",
          "idnes",
          "detail_flat.html");

      mvc.perform(post("/property/7/watch").with(user("test-user")).with(csrf()))
          .andExpect(redirectedUrl("/property/7"))
          .andExpect(
              flash()
                  .attribute(
                      "flash",
                      new Flash(
                          "ok",
                          "201",
                          "Added to the watchlist: "
                              + titleAfterFetch()
                              + ". Its page was read now.")));
      assertThat(
              jdbc.sql("select listing_id, added_via from watchlist where active")
                  .query((rs, n) -> rs.getLong(1) + "/" + rs.getString(2))
                  .list())
          .containsExactly(cheap + "/web");
      assertThat(page(get("/property/7")).getResponse().getContentAsString())
          .contains("on your watchlist")
          .contains("Unwatch");

      mvc.perform(post("/property/7/watch").with(user("test-user")).with(csrf()))
          .andExpect(
              flash()
                  .attribute(
                      "flash",
                      new Flash(
                          "info", "409", "Already on the watchlist (listing " + cheap + ").")));

      mvc.perform(post("/property/7/unwatch").with(user("test-user")).with(csrf()))
          .andExpect(redirectedUrl("/property/7"))
          .andExpect(flash().attribute("flash", Flash.ok("Removed from the watchlist.")));
      assertThat(jdbc.sql("select count(*) from watchlist where active").query(Long.class).single())
          .isZero();
    }

    String titleAfterFetch() {
      return jdbc.sql("select title from listing where id = :id")
          .param("id", cheap)
          .query(String.class)
          .single();
    }
  }

  @Test
  void anUnknownPropertyIs404() throws Exception {
    mvc.perform(get("/property/999").with(user("test-user"))).andExpect(status().isNotFound());
    mvc.perform(post("/property/999/watch").with(user("test-user")).with(csrf()))
        .andExpect(status().isNotFound());
  }

  @Test
  void aPropertyWithoutPriceOrPlaceStillRenders() throws Exception {
    db.property(8)
        .set("best_price_czk", null)
        .set("lat", null)
        .set("lon", null)
        .set("city", null)
        .set("district", null)
        .insert();
    String html = page(get("/property/8")).getResponse().getContentAsString();
    assertThat(html)
        .contains("unknown")
        .contains("No price observed yet.")
        .contains("No location known.")
        .contains("no active listing to watch")
        .doesNotContain("leaflet.js");
  }

  static int count(String haystack, String needle) {
    Matcher m = Pattern.compile(Pattern.quote(needle)).matcher(haystack);
    int n = 0;
    while (m.find()) {
      n++;
    }
    return n;
  }
}
