package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cz.propertytracker.bargain.BargainFixtures;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * The extra rules of the "New" inbox ({@link InboxProperties}): known price, flats' minimum rooms,
 * towns. They narrow the inbox of the interest scope only; the interest views are untouched.
 */
@WatchlistIntegrationTest
class NewInboxRulesIT {

  @Autowired WebApplicationContext context;
  @Autowired JdbcClient jdbc;
  @Autowired PropertyQueries properties;
  @Autowired InboxQueries configured;

  TestListings db;
  BargainFixtures fx;
  final Map<Long, String> names = new HashMap<>();

  @BeforeEach
  void seed() {
    db = new TestListings(jdbc);
    fx = new BargainFixtures(jdbc, db);
    fx.reset();
  }

  void flat(String name, Object... overrides) {
    names.put(fx.seed(name, overrides).propertyId(), name);
  }

  InboxQueries with(boolean price, Integer rooms, String... cities) {
    return new InboxQueries(jdbc, properties, new InboxProperties(price, rooms, List.of(cities)));
  }

  List<String> names(InboxQueries q, boolean all) {
    return q.inbox(all).stream().map(r -> names.get(r.property().propertyId())).sorted().toList();
  }

  List<String> names(InboxQueries q) {
    return names(q, false);
  }

  @Test
  void anUnknownPriceOrAPriceOnRequestIsExcludedForEveryType() {
    flat("ok");
    flat("null-price", "price_czk", null);
    flat("on-request", "price_czk", null, "price_on_request", true);
    flat("house-null", "property_type", "HOUSE", "disposition", null, "price_czk", null);
    flat("house-ok", "property_type", "HOUSE", "disposition", null);

    assertThat(names(with(true, null))).containsExactly("house-ok", "ok");
    assertThat(names(with(false, null)))
        .containsExactly("house-null", "house-ok", "null-price", "ok", "on-request");
    assertThat(with(true, null).unseenCount()).isEqualTo(2);
    assertThat(with(true, null).count(false)).isEqualTo(2);
  }

  @Test
  void minimumRoomsKeepsThreeAndUpAndExcludesUnknownAndSpecialDispositions() {
    for (String d :
        List.of("1+kk", "2+1", "3+kk", "3+1", "4+1", "5+kk", "10+1", "atyp", "garsoniera")) {
      flat("d" + d, "disposition", d);
    }
    flat("dnull", "disposition", null);
    flat("house", "property_type", "HOUSE", "disposition", null);

    assertThat(names(with(false, 3)))
        .containsExactly("d10+1", "d3+1", "d3+kk", "d4+1", "d5+kk", "house");
    assertThat(names(with(false, null))).hasSize(11);
  }

  @Test
  void townsMatchTheCityOrTheLocalityWordWhenTheCityIsUnknown() {
    flat("city", "city", "Ostrava");
    flat("case", "city", "OSTRAVA");
    flat("poruba", "city", null, "locality_text", "Ostrava - Poruba");
    flat("ostravice", "city", null, "locality_text", "Ostravice");
    flat("other", "city", "Havířov", "locality_text", "Havířov - Město");
    flat("nowhere", "city", null, "locality_text", null);
    flat("hyphen", "city", null, "locality_text", "Frýdek-Místek, Lískovec");
    flat("tesin", "city", "Český Těšín");

    assertThat(names(with(false, null, "Ostrava"))).containsExactly("case", "city", "poruba");
    assertThat(names(with(false, null, "Ostrava", "Frýdek-Místek", "Český Těšín")))
        .containsExactly("case", "city", "hyphen", "poruba", "tesin");
    assertThat(names(with(false, null))).hasSize(8);
    assertThat(with(false, null, "Ostrava").count(false)).isEqualTo(3);
  }

  @Test
  void aPropertyWithoutCityUsesTheLocalityOfAnyOfItsListings() {
    long p = fx.seed("one", "city", null, "locality_text", "Praha").propertyId();
    names.put(p, "one");
    fx.addListing(p, "two", "city", null, "locality_text", "Ostrava-Jih");

    assertThat(names(with(false, null, "Ostrava"))).containsExactly("one");
  }

  @Test
  void theRulesLeaveTheAllScopeAndTheInterestViewsAlone() {
    flat("ok");
    flat("null-price", "price_czk", null);
    flat("small", "disposition", "1+kk", "city", "Havířov");
    InboxQueries strict = with(true, 3, "Ostrava");

    assertThat(names(strict)).isEmpty();
    assertThat(names(strict, true)).containsExactly("null-price", "ok", "small");
    assertThat(jdbc.sql("select count(*) from v_interest_properties").query(Long.class).single())
        .isEqualTo(3);
    assertThat(jdbc.sql("select count(*) from v_interest_listings").query(Long.class).single())
        .isEqualTo(3);
  }

  @Test
  void theConfigurationDefaultsRequireAPriceOnly() {
    assertThat(configured.rules().requirePrice()).isTrue();
    assertThat(configured.rules().flatMinRooms()).isNull();
    assertThat(configured.rules().cities()).isEmpty();
    assertThat(configured.rules().describe()).isEqualTo("known price");
  }

  @Test
  void theDescriptionListsTheActiveRules() {
    assertThat(new InboxProperties(true, 3, List.of("Ostrava", " Havířov ", "Ostrava")).describe())
        .isEqualTo("known price · flats 3+ rooms · Ostrava, Havířov");
    assertThat(new InboxProperties(false, null, List.of()).describe()).isNull();
    assertThatThrownBy(() -> new InboxProperties(true, 0, List.of()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("INBOX_FLAT_MIN_ROOMS");
  }

  @Test
  void thePageSaysWhichRulesAreOnInTheInterestScopeOnly() throws Exception {
    flat("ok");
    MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

    String html =
        mvc.perform(get("/new").with(user("test-user")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String all =
        mvc.perform(get("/new").param("scope", "all").with(user("test-user")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(html).contains("Showing: known price");
    assertThat(all).doesNotContain("Showing:");
  }
}
