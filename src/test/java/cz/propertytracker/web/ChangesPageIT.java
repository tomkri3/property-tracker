package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cz.propertytracker.bargain.BargainFixtures;
import cz.propertytracker.bargain.BargainFixtures.Seeded;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * The "Changes" page on the real views: every kind of event, the day grouping, the periods, the
 * interest toggle (a gone property of interest still shows), the type filter and the login.
 */
@WatchlistIntegrationTest
class ChangesPageIT {

  @Autowired WebApplicationContext context;
  @Autowired JdbcClient jdbc;
  @Autowired ChangesQueries changes;

  MockMvc mvc;
  TestListings db;
  BargainFixtures fx;
  Instant now;

  @BeforeEach
  void seed() {
    mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    db = new TestListings(jdbc);
    fx = new BargainFixtures(jdbc, db);
    fx.reset();
    now = Instant.now();
  }

  String ago(Duration d) {
    return now.minus(d).toString();
  }

  Instant at(Duration d) {
    return now.minus(d);
  }

  void event(long listingId, Duration ago, String kind, String old, String value, boolean approx) {
    jdbc.sql(
            """
            insert into listing_event (listing_id, occurred_at, kind, old_value, new_value,
              approximate)
            values (:id, cast(:at as timestamptz), :kind, :old, :new, :approx)
            """)
        .param("id", listingId)
        .param("at", ago(ago))
        .param("kind", kind)
        .param("old", old)
        .param("new", value)
        .param("approx", approx)
        .update();
  }

  List<ChangesQueries.Change> recent(int days, boolean interest, String type, String kind) {
    return changes.recent(now, days, interest, type, kind);
  }

  ChangesQueries.Change only(String kind, long propertyId) {
    return recent(30, false, null, kind).stream()
        .filter(c -> c.propertyId() == propertyId)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void aPriceDropAndARiseComeFromTheListingPriceHistory() {
    Seeded drop = fx.seed("drop", "price_czk", 4_500_000L);
    db.price(drop.listingId(), ago(Duration.ofDays(20)), 5_000_000L);
    db.price(drop.listingId(), ago(Duration.ofDays(2)), 4_500_000L);
    Seeded rise = fx.seed("rise", "price_czk", 5_500_000L);
    db.price(rise.listingId(), ago(Duration.ofDays(3)), 5_000_000L);
    db.price(rise.listingId(), ago(Duration.ofDays(1)), 5_500_000L);
    // an on-request price in between is no price change, and the first price is no change
    Seeded quiet = fx.seed("quiet", "price_czk", 5_000_000L);
    db.price(quiet.listingId(), ago(Duration.ofDays(1)), 5_000_000L);

    ChangesQueries.Change d = only("PRICE_DROP", drop.propertyId());
    ChangesQueries.Change r = only("PRICE_RISE", rise.propertyId());

    assertThat(d.oldPrice()).isEqualTo(5_000_000L);
    assertThat(d.newPrice()).isEqualTo(4_500_000L);
    assertThat(d.pct()).isEqualByComparingTo("-10.0");
    assertThat(r.pct()).isEqualByComparingTo("10.0");
    assertThat(recent(30, false, null, null))
        .extracting(ChangesQueries.Change::propertyId)
        .containsExactly(rise.propertyId(), drop.propertyId());
  }

  @Test
  void theStatusEventsAreRead() {
    Seeded res = fx.seed("res", "reserved", true);
    event(res.listingId(), Duration.ofHours(5), "RESERVED", null, null, false);
    Seeded off = fx.seed("off");
    event(off.listingId(), Duration.ofHours(4), "UNRESERVED", null, null, false);
    Seeded sold =
        fx.seed("sold", "status", "SOLD_CONFIRMED", "removed_at", ago(Duration.ofDays(1)));
    event(
        sold.listingId(),
        Duration.ofDays(1),
        "SOLD_CONFIRMED",
        "ACTIVE",
        "remax_sold_badge",
        false);
    Seeded back = fx.seed("back");
    event(back.listingId(), Duration.ofHours(1), "RELISTED", "REMOVED", "ACTIVE", false);

    assertThat(only("RESERVED", res.propertyId()).listingId()).isEqualTo(res.listingId());
    assertThat(only("UNRESERVED", off.propertyId()).kind()).isEqualTo("UNRESERVED");
    assertThat(only("SOLD_CONFIRMED", sold.propertyId()).source()).isEqualTo("v");
    assertThat(only("RELISTED", back.propertyId()).approximate()).isFalse();
  }

  @Test
  void aRemovalIsProbablySoldOnlyWhenNoOtherListingIsOnTheMarket() {
    Seeded alone = fx.seed("alone", "status", "REMOVED", "removed_at", ago(Duration.ofDays(1)));
    event(
        alone.listingId(), Duration.ofDays(1), "REMOVED", "MISSING", "idnes_inactive_page", false);
    Seeded twin = fx.seed("twin", "status", "REMOVED", "removed_at", ago(Duration.ofDays(1)));
    event(twin.listingId(), Duration.ofDays(1), "REMOVED", "ACTIVE", "http_404", false);
    fx.addListing(twin.propertyId(), "twin-b", "source", "bazos");
    Seeded expired = fx.seed("expired", "status", "REMOVED", "removed_at", ago(Duration.ofDays(1)));
    event(expired.listingId(), Duration.ofDays(1), "REMOVED", "ACTIVE", "expired", true);

    ChangesQueries.Change a = only("REMOVED", alone.propertyId());
    ChangesQueries.Change t = only("REMOVED", twin.propertyId());
    ChangesQueries.Change e = only("REMOVED", expired.propertyId());

    assertThat(a.probablySold()).isTrue();
    assertThat(a.listedElsewhere()).isFalse();
    assertThat(t.probablySold()).isFalse();
    assertThat(t.listedElsewhere()).isTrue();
    assertThat(e.expired()).isTrue();
    assertThat(e.probablySold()).isFalse();
    assertThat(e.approximate()).isTrue();
  }

  @Test
  void aPropertyLevelRepostIsRelistedOnTheNewListing() {
    Seeded old = fx.seed("old", "status", "REMOVED", "removed_at", ago(Duration.ofDays(9)));
    long repost = fx.addListing(old.propertyId(), "new", "source", "remax");
    jdbc.sql(
            "update listing set relisted_at = cast(:at as timestamptz),"
                + " relisted_as_listing_id = :n where id = :id")
        .param("at", ago(Duration.ofDays(2)))
        .param("n", repost)
        .param("id", old.listingId())
        .update();

    ChangesQueries.Change c = only("RELISTED", old.propertyId());

    assertThat(c.listingId()).isEqualTo(repost);
    assertThat(c.source()).isEqualTo("remax");
  }

  @Test
  void thePeriodCutsOldEventsAndTheNewestComeFirst() {
    Seeded p1 = fx.seed("p1");
    event(p1.listingId(), Duration.ofDays(1), "RESERVED", null, null, false);
    event(p1.listingId(), Duration.ofDays(10), "UNRESERVED", null, null, false);
    event(p1.listingId(), Duration.ofDays(20), "RESERVED", null, null, false);
    event(p1.listingId(), Duration.ofDays(40), "UNRESERVED", null, null, false);

    assertThat(recent(7, false, null, null)).hasSize(1);
    assertThat(recent(14, false, null, null)).hasSize(2);
    List<ChangesQueries.Change> thirty = recent(30, false, null, null);
    assertThat(thirty).hasSize(3);
    assertThat(thirty)
        .extracting(ChangesQueries.Change::at)
        .isSortedAccordingTo(java.util.Comparator.reverseOrder());
  }

  @Test
  void theInterestToggleAndTheTypeFilter() {
    Seeded mine = fx.seed("mine", "price_czk", 4_000_000L);
    Seeded dear = fx.seed("dear", "price_czk", 9_000_000L);
    Seeded house = fx.house("Ostrava", "Ostrava-město", 6_000_000);
    // a gone property of interest still shows; a gone one over the limit does not
    Seeded goneMine =
        fx.seed(
            "gone-mine",
            "status",
            "REMOVED",
            "price_czk",
            4_000_000L,
            "removed_at",
            ago(Duration.ofDays(1)));
    Seeded goneDear =
        fx.seed(
            "gone-dear",
            "status",
            "REMOVED",
            "price_czk",
            9_000_000L,
            "removed_at",
            ago(Duration.ofDays(1)));
    for (Seeded s : List.of(mine, dear, house, goneMine, goneDear)) {
      event(s.listingId(), Duration.ofHours(3), "RESERVED", null, null, false);
    }

    assertThat(ids(recent(7, true, null, null)))
        .containsExactlyInAnyOrder(mine.propertyId(), house.propertyId(), goneMine.propertyId());
    assertThat(ids(recent(7, false, null, null))).hasSize(5);
    assertThat(ids(recent(7, false, "HOUSE", null))).containsExactly(house.propertyId());
    assertThat(ids(recent(7, false, "FLAT", null))).hasSize(4);
    assertThat(ids(recent(7, false, "nonsense", null))).hasSize(5);
    assertThat(recent(7, false, null, "REMOVED")).isEmpty();
    assertThat(recent(7, false, null, "RESERVED")).hasSize(5);
  }

  List<Long> ids(List<ChangesQueries.Change> rows) {
    return rows.stream().map(ChangesQueries.Change::propertyId).toList();
  }

  @Test
  void thePageGroupsByDayLinksToThePropertyAndNeedsALogin() throws Exception {
    Seeded drop = fx.seed("drop", "price_czk", 4_500_000L);
    db.price(drop.listingId(), ago(Duration.ofDays(3)), 5_000_000L);
    db.price(drop.listingId(), ago(Duration.ofHours(30)), 4_500_000L);
    Seeded gone = fx.seed("gone", "status", "REMOVED", "removed_at", ago(Duration.ofDays(1)));
    event(gone.listingId(), Duration.ofHours(5), "REMOVED", "MISSING", "http_404", false);

    String html =
        mvc.perform(get("/changes").with(user("test-user")))
            .andExpect(status().isOk())
            .andExpect(
                header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andReturn()
            .getResponse()
            .getContentAsString()
            .replaceAll("[\u00a0\u202f]", " ");

    assertThat(html).contains("price drop").contains("4 500 000").contains("5 000 000");
    assertThat(html).contains("probably sold").contains("gone");
    assertThat(html).contains("/property/" + drop.propertyId());
    assertThat(html).contains("href=\"/changes\"");
    assertThat(html).contains("<h2>");
    // the period selector, with the choice kept
    String fourteen =
        mvc.perform(get("/changes").param("days", "14").param("type", "HOUSE").with(user("u")))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(fourteen).containsPattern("<option value=\"14\"[^>]*selected");
    assertThat(fourteen).contains("No changes in this period.");
    assertThat(
            mvc.perform(get("/changes").param("days", "999").with(user("u")))
                .andReturn()
                .getResponse()
                .getContentAsString())
        .containsPattern("<option value=\"7\"[^>]*selected");

    mvc.perform(get("/changes"))
        .andExpect(status().is3xxRedirection())
        .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("/login")));
  }
}
