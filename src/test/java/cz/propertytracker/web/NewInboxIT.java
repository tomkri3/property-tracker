package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cz.propertytracker.bargain.BargainFixtures;
import cz.propertytracker.bargain.BargainFixtures.Seeded;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * The "New" inbox on the real views: what it lists, "Seen" and "Mark all seen", resurfacing when a
 * property gets another listing (and not on a price change), the {@code /go/{listingId}} redirect
 * (only the stored URL, 404 for an unknown id, login required) and the CSRF rule of the forms.
 */
@WatchlistIntegrationTest
class NewInboxIT {

  @Autowired WebApplicationContext context;
  @Autowired JdbcClient jdbc;
  @Autowired InboxQueries inbox;
  @Autowired PropertyQueries propertyQueries;

  MockMvc mvc;
  TestListings db;
  BargainFixtures fx;

  Seeded a;
  Seeded b;
  Seeded expensive;

  @BeforeEach
  void seed() {
    mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    db = new TestListings(jdbc);
    fx = new BargainFixtures(jdbc, db);
    fx.reset();
    a =
        fx.seed(
            "a",
            "source",
            "idnes",
            "price_czk",
            4_000_000L,
            "first_seen_at",
            "2026-12-01T10:00:00Z");
    b =
        fx.seed(
            "b",
            "source",
            "bazos",
            "price_czk",
            5_000_000L,
            "first_seen_at",
            "2026-12-02T10:00:00Z");
    // over the 7 M Kč limit: only in "all"
    expensive = fx.seed("x", "price_czk", 9_000_000L, "first_seen_at", "2026-12-03T10:00:00Z");
  }

  List<Long> ids(boolean all) {
    return inbox.inbox(all).stream().map(r -> r.property().propertyId()).toList();
  }

  void seeAll() {
    jdbc.sql("insert into listing_seen (listing_id) select id from listing on conflict do nothing")
        .update();
  }

  MvcResult page(String... params) throws Exception {
    var r = get("/new").with(user("test-user"));
    for (int i = 0; i < params.length; i += 2) {
      r.param(params[i], params[i + 1]);
    }
    return mvc.perform(r).andExpect(status().isOk()).andReturn();
  }

  @Test
  void theInboxHoldsTheInterestPropertiesNewestFirstAndAllWithTheToggle() {
    assertThat(ids(false)).containsExactly(b.propertyId(), a.propertyId());
    assertThat(ids(true)).containsExactly(expensive.propertyId(), b.propertyId(), a.propertyId());
    assertThat(inbox.unseenCount()).isEqualTo(2);
  }

  @Test
  void aListingSeenBeforeTheBaselineIsNotNew() {
    jdbc.sql("insert into listing_seen (listing_id) values (:id)")
        .param("id", a.listingId())
        .update();

    assertThat(ids(false)).containsExactly(b.propertyId());
  }

  @Test
  void markingAPropertySeenRemovesItAndLeavesTheOthers() {
    int marked = inbox.markProperty(a.propertyId(), null);

    assertThat(marked).isEqualTo(1);
    assertThat(ids(false)).containsExactly(b.propertyId());
    assertThat(inbox.unseenCount()).isEqualTo(1);
    // idempotent
    assertThat(inbox.markProperty(a.propertyId(), null)).isZero();
  }

  @Test
  void aSeenPropertyResurfacesWhenItGetsAListingOnAnotherSite() {
    inbox.markProperty(a.propertyId(), null);
    assertThat(ids(false)).doesNotContain(a.propertyId());

    fx.addListing(
        a.propertyId(),
        "a-bazos",
        "source",
        "bazos",
        "price_czk",
        4_100_000L,
        "first_seen_at",
        "2026-12-09T10:00:00Z");

    List<InboxQueries.Row> rows = inbox.inbox(false);
    InboxQueries.Row row =
        rows.stream()
            .filter(r -> r.property().propertyId() == a.propertyId())
            .findFirst()
            .orElseThrow();
    assertThat(row.hadSeen()).isTrue();
    assertThat(row.relisted()).isFalse();
    assertThat(row.newSources()).containsExactly("bazos");
    // newest first: it is on top
    assertThat(rows.getFirst().property().propertyId()).isEqualTo(a.propertyId());
    // both of its sources are linked
    assertThat(row.links())
        .extracting(InboxQueries.Link::source)
        .containsExactlyInAnyOrder("idnes", "bazos");
  }

  @Test
  void aRepostOfARemovedListingIsLabelledRelisted() {
    jdbc.sql(
            "update listing set status = 'REMOVED', removed_at = '2026-12-05T10:00:00Z' where id = :id")
        .param("id", a.listingId())
        .update();
    inbox.markProperty(a.propertyId(), null);
    long repost =
        fx.addListing(
            a.propertyId(),
            "a-again",
            "source",
            "remax",
            "price_czk",
            3_900_000L,
            "first_seen_at",
            "2026-12-08T10:00:00Z");
    jdbc.sql(
            "update listing set relisted_at = '2026-12-08T10:00:00Z', relisted_as_listing_id = :n where id = :id")
        .param("n", repost)
        .param("id", a.listingId())
        .update();

    InboxQueries.Row row =
        inbox.inbox(false).stream()
            .filter(r -> r.property().propertyId() == a.propertyId())
            .findFirst()
            .orElseThrow();

    assertThat(row.hadSeen()).isTrue();
    assertThat(row.relisted()).isTrue();
  }

  @Test
  void aPriceChangeAloneDoesNotBringAPropertyBack() {
    inbox.markProperty(a.propertyId(), null);

    jdbc.sql("update listing set price_czk = 3_000_000, last_seen_at = now() where id = :id")
        .param("id", a.listingId())
        .update();
    db.price(a.listingId(), "2026-12-10T10:00:00Z", 3_000_000L);

    assertThat(ids(false)).doesNotContain(a.propertyId());
  }

  @Test
  void aListingThatIsNotOnTheMarketDoesNotKeepAPropertyInTheInbox() {
    inbox.markProperty(a.propertyId(), null);
    long gone =
        fx.addListing(
            a.propertyId(),
            "a-gone",
            "source",
            "bazos",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-04T10:00:00Z");

    assertThat(gone).isPositive();
    assertThat(ids(false)).doesNotContain(a.propertyId());
  }

  @Test
  void aListingThatArrivedAfterThePageWasDrawnStaysNew() {
    Instant drawn = Instant.parse("2026-12-05T00:00:00Z");
    fx.addListing(
        a.propertyId(), "a-late", "source", "bazos", "first_seen_at", "2026-12-09T10:00:00Z");

    inbox.markProperty(a.propertyId(), drawn);

    // the idnes listing (12-01) is seen, the late bazos one (12-09) is not
    InboxQueries.Row row =
        inbox.inbox(false).stream()
            .filter(r -> r.property().propertyId() == a.propertyId())
            .findFirst()
            .orElseThrow();
    assertThat(row.newSources()).containsExactly("bazos");
    assertThat(row.hadSeen()).isTrue();
  }

  @Test
  void thePageListsTheRowsWithTheBadgeAndRoutesListingLinksThroughGo() throws Exception {
    String html = page().getResponse().getContentAsString();

    assertThat(html).contains("id=\"new-badge\"");
    assertThat(html).contains("/go/" + a.listingId()).contains("/go/" + b.listingId());
    // the stored URLs themselves are never linked from this page
    assertThat(html).doesNotContain("https://example.test/");
    assertThat(html).contains("Mark all seen");
    // the forms carry the CSRF token
    assertThat(html).contains("name=\"_csrf\"");
    assertThat(html).contains("hx-post=\"/new/" + a.propertyId() + "/seen\"");
    assertThat(page("scope", "all").getResponse().getContentAsString())
        .contains("/go/" + expensive.listingId());
  }

  @Test
  void seenWithHtmxAnswersTheBadgeOutOfBandAndEmptiesTheRow() throws Exception {
    String body =
        mvc.perform(
                post("/new/" + a.propertyId() + "/seen")
                    .with(user("test-user"))
                    .with(csrf())
                    .header("HX-Request", "true"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(body).contains("id=\"new-badge\"").contains("hx-swap-oob=\"true\"");
    assertThat(body).containsPattern(">\\s*1\\s*</span>");
    assertThat(body).doesNotContain("<li");
    assertThat(ids(false)).containsExactly(b.propertyId());
  }

  @Test
  void seenWithoutHtmxRedirectsBackToTheInbox() throws Exception {
    mvc.perform(post("/new/" + a.propertyId() + "/seen").with(user("test-user")).with(csrf()))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", "/new"));
    assertThat(ids(false)).containsExactly(b.propertyId());
  }

  @Test
  void postsNeedTheCsrfTokenAndALogin() throws Exception {
    mvc.perform(post("/new/" + a.propertyId() + "/seen").with(user("test-user")))
        .andExpect(status().isForbidden());
    mvc.perform(post("/new/seen-all").with(user("test-user"))).andExpect(status().isForbidden());
    mvc.perform(post("/new/" + a.propertyId() + "/seen").with(csrf()))
        .andExpect(status().is3xxRedirection())
        .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("/login")));
    assertThat(ids(false)).hasSize(2);
  }

  @Test
  void markAllSeenMarksTheShownPropertiesOnly() throws Exception {
    mvc.perform(
            post("/new/seen-all")
                .with(user("test-user"))
                .with(csrf())
                .param("id", String.valueOf(a.propertyId()), String.valueOf(b.propertyId()))
                .param("asOf", String.valueOf(Instant.now().toEpochMilli())))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", "/new"));

    assertThat(ids(false)).isEmpty();
    // the property of the "all" scope that was not on the page is still new
    assertThat(ids(true)).containsExactly(expensive.propertyId());
    assertThat(page().getResponse().getContentAsString()).contains("Nothing new.");
  }

  @Test
  void markAllSeenWithAnOldTimestampSparesLaterListings() throws Exception {
    fx.addListing(
        a.propertyId(), "a-late", "source", "bazos", "first_seen_at", "2026-12-09T10:00:00Z");
    long asOf = Instant.parse("2026-12-05T00:00:00Z").toEpochMilli();

    mvc.perform(
            post("/new/seen-all")
                .with(user("test-user"))
                .with(csrf())
                .param("id", String.valueOf(a.propertyId()))
                .param("asOf", String.valueOf(asOf)))
        .andExpect(status().isFound());

    assertThat(ids(false)).containsExactly(a.propertyId(), b.propertyId());
  }

  @Test
  void goRedirectsToTheStoredUrlAndMarksThePropertySeen() throws Exception {
    long twin =
        fx.addListing(
            a.propertyId(), "a-twin", "source", "bazos", "url", "https://example.test/twin");

    mvc.perform(get("/go/" + a.listingId()).with(user("test-user")))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", "https://example.test/a"));

    // the whole property is seen, the other listing too
    assertThat(ids(false)).containsExactly(b.propertyId());
    assertThat(
            jdbc.sql("select count(*) from listing_seen where listing_id in (:a, :t)")
                .param("a", a.listingId())
                .param("t", twin)
                .query(Long.class)
                .single())
        .isEqualTo(2);
  }

  @Test
  void goNeverFollowsAUrlFromTheRequest() throws Exception {
    mvc.perform(
            get("/go/" + a.listingId())
                .param("url", "https://evil.example/")
                .param("redirect", "https://evil.example/")
                .header("Referer", "https://evil.example/")
                .with(user("test-user")))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", "https://example.test/a"));
  }

  @Test
  void goAnswers404ForAnUnknownListingAndForAStoredUrlThatIsNotHttp() throws Exception {
    mvc.perform(get("/go/999999").with(user("test-user"))).andExpect(status().isNotFound());
    jdbc.sql("update listing set url = 'javascript:alert(1)' where id = :id")
        .param("id", a.listingId())
        .update();
    mvc.perform(get("/go/" + a.listingId()).with(user("test-user")))
        .andExpect(status().isNotFound());
    // nothing was marked by the refused request
    assertThat(ids(false)).contains(a.propertyId());
  }

  @Test
  void goNeedsALogin() throws Exception {
    mvc.perform(get("/go/" + a.listingId()))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", org.hamcrest.Matchers.endsWith("/login")));
    assertThat(ids(false)).contains(a.propertyId());
  }

  @Test
  void goMarksAListingWithoutAPropertyAndDoesNotFail() throws Exception {
    long loose = db.listing("loose", "url", "https://example.test/loose");

    mvc.perform(get("/go/" + loose).with(user("test-user")))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", "https://example.test/loose"));

    assertThat(
            jdbc.sql("select count(*) from listing_seen where listing_id = :id")
                .param("id", loose)
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void seenStateSurvivesARebuildOfThePropertyIds() {
    inbox.markProperty(a.propertyId(), null);
    // a rebuild may give the listing another property id; the state is on the listing
    long other =
        jdbc.sql("insert into property default values returning id").query(Long.class).single();
    jdbc.sql("update listing set property_id = :p where id = :id")
        .param("p", other)
        .param("id", a.listingId())
        .update();

    assertThat(ids(false)).doesNotContain(other).doesNotContain(a.propertyId());
  }

  @Test
  void anEmptyInboxShowsAZeroBadge() throws Exception {
    seeAll();

    String html = page().getResponse().getContentAsString();

    assertThat(html).contains("Nothing new.");
    assertThat(html).containsPattern("id=\"new-badge\"[^>]*>0<");
  }

  // --- sorting, type filter and the map ------------------------------------------------------

  @Test
  void sortsByPriceAndPricePerSquareMetreLowestFirstWithUnknownLast() {
    Seeded big =
        fx.seed(
            "big",
            "price_czk",
            4_500_000L,
            "usable_area_m2",
            100,
            "first_seen_at",
            "2026-12-04T10:00:00Z");
    Seeded noPrice = fx.seed("np", "price_czk", null, "first_seen_at", "2026-12-05T10:00:00Z");

    assertThat(sorted("price", null))
        .containsExactly(a.propertyId(), big.propertyId(), b.propertyId(), noPrice.propertyId());
    // per m2: big 45 000, a 80 000, b 100 000, no price last
    assertThat(sorted("ppm", null))
        .containsExactly(big.propertyId(), a.propertyId(), b.propertyId(), noPrice.propertyId());
    assertThat(sorted("newest", null))
        .containsExactly(noPrice.propertyId(), big.propertyId(), b.propertyId(), a.propertyId());
    // an unknown sort is newest
    assertThat(sorted("nonsense", null)).isEqualTo(sorted("newest", null));
  }

  @Test
  void sortsByTheBargainDiscountBiggestFirstAndTheRestLast() {
    fx.flats("Brno", "Brno-město", "3+1", 5_000_000, 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    Seeded cheap = fx.flat("Brno", "Brno-město", "3+1", 3_000_000);
    Seeded fair = fx.flat("Brno", "Brno-město", "3+1", 4_000_000);

    List<Long> order = sorted("bargain", null);

    assertThat(order.subList(0, 2)).containsExactly(cheap.propertyId(), fair.propertyId());
    // properties without a comparison come after, newest first
    assertThat(order.indexOf(b.propertyId())).isLessThan(order.indexOf(a.propertyId()));
    assertThat(order.indexOf(a.propertyId())).isGreaterThan(1);
  }

  @Test
  void theTypeFilterKeepsFlatsOrHousesAndItsCount() {
    Seeded house = fx.house("Ostrava", "Ostrava-město", 6_000_000);

    assertThat(sorted("newest", "HOUSE")).containsExactly(house.propertyId());
    assertThat(sorted("newest", "FLAT")).containsExactly(b.propertyId(), a.propertyId());
    assertThat(sorted("newest", "all")).hasSize(3);
    assertThat(inbox.count(false, "HOUSE")).isEqualTo(1);
    assertThat(inbox.count(false, "FLAT")).isEqualTo(2);
  }

  List<Long> sorted(String sort, String type) {
    // the inbox rules are off here: this test is about the order, including unknown prices
    InboxQueries unruled =
        new InboxQueries(jdbc, propertyQueries, new InboxProperties(false, null, List.of()));
    return unruled.inbox(false, sort, type).stream().map(r -> r.property().propertyId()).toList();
  }

  @Test
  void sortAndTypeComeFromTheQueryAndSurviveSeen() throws Exception {
    fx.house("Ostrava", "Ostrava-město", 6_000_000);

    String html = page("sort", "price", "type", "FLAT").getResponse().getContentAsString();

    assertThat(html).containsPattern("<option value=\"price\"[^>]*selected");
    assertThat(html).containsPattern("name=\"type\" value=\"FLAT\"[^>]*checked");
    assertThat(html).contains("name=\"sort\" value=\"price\"");
    assertThat(html).doesNotContain("Prodej domu");
    mvc.perform(
            post("/new/" + a.propertyId() + "/seen")
                .with(user("test-user"))
                .with(csrf())
                .param("sort", "ppm")
                .param("type", "HOUSE")
                .param("scope", "all"))
        .andExpect(status().isFound())
        .andExpect(header().string("Location", "/new?scope=all&sort=ppm&type=HOUSE"));
  }

  @Test
  void theMapListsPositionedPropertiesAndSkipsTheOthers() throws Exception {
    Seeded nowhere = fx.seed("nowhere", "lat", null, "lon", null);

    String html = page().getResponse().getContentAsString();

    assertThat(html).contains("id=\"inbox-map\"");
    assertThat(html).contains("/js/new-map.js").contains("/vendor/leaflet-1.9.4/leaflet.js");
    assertThat(html).contains("data-lat=\"49.8209\"").contains("data-lon=\"18.2625\"");
    assertThat(html).contains("data-href=\"/property/" + a.propertyId() + "\"");
    assertThat(html).contains("2 of 3 on the map");
    assertThat(html.split("data-lat=", -1)).hasSize(3);
    // the property without a position is listed, but has no coordinates
    assertThat(html).contains("/property/" + nowhere.propertyId());
    // no inline script (CSP): every script tag has a src
    assertThat(html.split("<script", -1).length).isEqualTo(html.split("<script src=", -1).length);
  }

  @Test
  void theMapRespectsTheInterestToggle() throws Exception {
    assertThat(page().getResponse().getContentAsString())
        .doesNotContain("/property/" + expensive.propertyId());
    assertThat(page("scope", "all").getResponse().getContentAsString())
        .contains("data-href=\"/property/" + expensive.propertyId() + "\"");
  }
}
