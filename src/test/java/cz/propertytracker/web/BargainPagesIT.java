package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cz.propertytracker.bargain.BargainFixtures;
import cz.propertytracker.bargain.BargainFixtures.Seeded;
import cz.propertytracker.bargain.BargainProfileSeeder;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** {@code /bargains}, and the bargain badge on the properties list and in the inbox. */
@WatchlistIntegrationTest
class BargainPagesIT {

  @Autowired WebApplicationContext context;
  @Autowired JdbcClient jdbc;
  @Autowired BargainProfileSeeder seeder;

  MockMvc mvc;
  Seeded cheap;
  Seeded cut;
  Seeded ordinary;
  Seeded pricey;

  @BeforeEach
  void seed() {
    seeder.seed();
    mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    TestListings db = new TestListings(jdbc);
    BargainFixtures fx = new BargainFixtures(jdbc, db);
    fx.reset();
    ordinary = fx.flat("Ostrava", "Ostrava-město", "2+kk", 5_000_000);
    fx.flats("Ostrava", "Ostrava-město", "2+kk", 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    cheap = fx.flat("Ostrava", "Ostrava-město", "2+kk", 3_500_000);
    cut = fx.flat("Ostrava", "Ostrava-město", "3+1", 4_500_000);
    db.price(cut.listingId(), "2026-10-01T10:00:00Z", 5_000_000L);
    db.price(cut.listingId(), "2026-11-15T10:00:00Z", 4_500_000L);
    fx.flats(
        "Havířov", "Karviná", "5+1", 12_000_000, 12_000_000, 12_000_000, 12_000_000, 12_000_000);
    pricey = fx.flat("Havířov", "Karviná", "5+1", 9_000_000);
  }

  String body(String path, String... params) throws Exception {
    return result(path, params).getResponse().getContentAsString();
  }

  MvcResult result(String path, String... params) throws Exception {
    var r = get(path).with(user("test-user"));
    for (int i = 0; i < params.length; i += 2) {
      r.param(params[i], params[i + 1]);
    }
    return mvc.perform(r).andExpect(status().isOk()).andReturn();
  }

  long total(String path, String... params) throws Exception {
    ResultPage<?> page =
        (ResultPage<?>) result(path, params).getModelAndView().getModel().get("page");
    return page.total();
  }

  @Test
  void theBargainsPageListsTheInterestBargainsBiggestDiscountFirst() throws Exception {
    String html = body("/bargains");

    assertThat(total("/bargains")).isEqualTo(2);
    assertThat(html).contains("(my interest)");
    assertThat(html)
        .contains("/property/" + cheap.propertyId())
        .contains("/property/" + cut.propertyId());
    assertThat(html).doesNotContain("/property/" + ordinary.propertyId() + "\"");
    assertThat(html).doesNotContain("/property/" + pricey.propertyId() + "\"");
    assertThat(html.indexOf("/property/" + cheap.propertyId()))
        .isLessThan(html.indexOf("/property/" + cut.propertyId()));
    assertThat(html).contains("bargain −30 % vs median").contains("price cut −10 %");
    assertThat(html)
        .contains("median " + Format.czkText(100_000) + "/m² of 5 comparables in the same town")
        .contains("asked up to " + Format.czkText(5_000_000) + ", lowered 2026-11-15");
  }

  @Test
  void theScopeTypeAndKindFilters() throws Exception {
    assertThat(total("/bargains", "scope", "all")).isEqualTo(3);
    assertThat(body("/bargains", "scope", "all")).contains("/property/" + pricey.propertyId());
    assertThat(total("/bargains", "kind", "price_drop")).isEqualTo(1);
    assertThat(body("/bargains", "kind", "price_drop"))
        .contains("/property/" + cut.propertyId())
        .doesNotContain("/property/" + cheap.propertyId() + "\"");
    assertThat(total("/bargains", "type", "HOUSE")).isZero();
    assertThat(body("/bargains", "type", "HOUSE")).contains("No bargain matches");
    // nonsense falls back to the defaults
    assertThat(total("/bargains", "kind", "x", "type", "x", "page", "-3")).isEqualTo(2);
  }

  @Test
  void thePropertiesListAndTheInboxShowTheBadge() throws Exception {
    assertThat(body("/")).contains("bargain −30 % vs median").contains("price cut −10 %");
    assertThat(body("/new")).contains("bargain −30 % vs median");
    assertThat(body("/")).contains("href=\"/bargains\"");
  }

  void describe(Seeded s, String text) {
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload, description_text)
            values (:id, now(), '{}'::jsonb, :text)
            """)
        .param("id", s.listingId())
        .param("text", text)
        .update();
  }

  @Test
  void flaggedBargainsAreHiddenUnlessAskedFor() throws Exception {
    describe(cheap, "Prodej v rámci insolvenčního řízení.");

    assertThat(total("/bargains")).isEqualTo(1);
    assertThat(body("/bargains"))
        .doesNotContain("/property/" + cheap.propertyId() + "\"")
        .contains("/property/" + cut.propertyId())
        .contains("Show flagged");

    assertThat(total("/bargains", "flagged", "true")).isEqualTo(2);
    String html = body("/bargains", "flagged", "true");
    assertThat(html)
        .contains("/property/" + cheap.propertyId())
        .contains("badge flag")
        .contains("auction / insolvency");
  }

  @Test
  void theRedFlagAndTheRenovationBadgesShowOnEveryList() throws Exception {
    describe(cheap, "Dům je určen k demolici, případně k rekonstrukci.");
    describe(ordinary, "Byt po celkové rekonstrukci.");

    for (String page : new String[] {"/", "/new"}) {
      String html = body(page);
      assertThat(html).as(page).contains("badge flag").contains("demolition");
      assertThat(html).as(page).contains("badge reno").contains("renovated");
      // a flagged property carries no green bargain badge
      assertThat(html).as(page).doesNotContain("bargain −30 % vs median");
    }
    String all = body("/bargains", "flagged", "true");
    assertThat(all).contains("needs renovation").contains("demolition");
  }

  @Test
  void thePageNeedsALogin() throws Exception {
    mvc.perform(get("/bargains")).andExpect(status().is3xxRedirection());
  }
}
