package cz.propertytracker.web;

import static cz.propertytracker.web.WebFixtures.T0;
import static cz.propertytracker.web.WebFixtures.T1;
import static cz.propertytracker.web.WebFixtures.T2;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cz.propertytracker.web.RemovedQueries.RemovedRow;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * {@code /removed}: removed and sold listings with last asking price, days on market and evidence;
 * sold-before-tracking rows left out; relisted ones in their own list.
 */
@WebUiTest
class RemovedPageIT {

  @Autowired MockMvc mvc;
  @Autowired JdbcClient jdbc;
  WebFixtures db;

  @BeforeEach
  void clean() {
    db = new WebFixtures(jdbc);
    db.truncate();
  }

  MvcResult page(String... params) throws Exception {
    var r = get("/removed").with(user("test-user"));
    for (int i = 0; i < params.length; i += 2) {
      r.param(params[i], params[i + 1]);
    }
    return mvc.perform(r).andExpect(status().isOk()).andReturn();
  }

  @SuppressWarnings("unchecked")
  static ResultPage<RemovedRow> model(MvcResult r, String name) {
    return (ResultPage<RemovedRow>) r.getModelAndView().getModel().get(name);
  }

  @Test
  void removedSoldAndRelistedListings() throws Exception {
    db.property(10).insert();
    long removed =
        db.listing(10L)
            .set("status", "REMOVED")
            .set("removed_at", T1)
            .set("last_seen_at", T1)
            .set("removal_evidence", "idnes_inactive_page")
            .set("price_czk", 6_000_000L)
            .insert();
    db.price(removed, T0, 6_500_000L);
    db.price(removed, T1.minus(Duration.ofHours(1)), 6_000_000L);
    long soldBefore =
        db.listing(null)
            .set("source", "remax")
            .set("status", "SOLD_CONFIRMED")
            .set("removed_at", T0)
            .set("removal_evidence", "remax_sold_badge")
            .set("sold_before_tracking", true)
            .insert();
    long sold =
        db.listing(null)
            .set("source", "remax")
            .set("url", "https://www.remax-czech.cz/reality/detail/900103/x")
            .set("status", "SOLD_CONFIRMED")
            .set("removed_at", T2)
            .set("removal_evidence", "remax_sold_badge")
            .set("title", "<script>alert(1)</script>")
            .insert();
    long relisted =
        db.listing(null)
            .set("source", "bazos")
            .set("status", "REMOVED")
            .set("removed_at", T1)
            .set("last_seen_at", T1)
            .set("removal_evidence", "http_410")
            .insert();
    db.relisted(relisted);

    MvcResult r = page();
    assertThat(model(r, "removed").rows())
        .extracting(RemovedRow::listingId)
        // relisted is information only: a removal nothing else of its property followed is a
        // probable sale whether or not it was a re-post
        .containsExactly(sold, relisted, removed)
        .doesNotContain(soldBefore);
    assertThat(model(r, "relisted").rows())
        .extracting(RemovedRow::listingId)
        .containsExactly(relisted);
    RemovedRow row = model(r, "removed").rows().get(2);
    assertThat(row.daysOnMarket()).isEqualTo(4);
    assertThat(row.lastPriceCzk()).isEqualTo(6_000_000L);
    assertThat(row.propertyId()).isEqualTo(10L);

    String html = r.getResponse().getContentAsString();
    assertThat(html)
        .contains("6 000 000 Kč")
        .contains("−7.7 %")
        .contains("idnes page says inactive")
        .contains("RE/MAX marks it sold")
        .contains("page gone (410)")
        .contains("sold (confirmed)")
        .contains("href=\"/property/10\"")
        .contains(
            "href=\"https://www.remax-czech.cz/reality/detail/900103/x\" target=\"_blank\""
                + " rel=\"noopener noreferrer\"")
        .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
        .doesNotContain("<script>alert(1)</script>");
    assertThat(html.indexOf("id=\"relisted\"")).isGreaterThan(html.indexOf("id=\"removed\""));
  }

  @Test
  void aRemovedListingWhoseSiblingIsStillOnTheMarketIsListedElsewhere() throws Exception {
    db.property(10).insert();
    db.property(11).insert();
    db.property(12).insert();
    db.property(13).insert();
    // property 10: removed on idnes, still ACTIVE on bazos
    long goneOnIdnes =
        db.listing(10L)
            .set("status", "REMOVED")
            .set("removed_at", T1)
            .set("price_czk", 5_000_000L)
            .insert();
    long stillOnBazos =
        db.listing(10L)
            .set("source", "bazos")
            .set("url", "https://reality.bazos.cz/inzerat/1/x.php")
            .insert();
    // property 11: removed, a sibling is MISSING (still counts); another sibling REMOVED (does not)
    long goneAlso = db.listing(11L).set("status", "REMOVED").set("removed_at", T1).insert();
    db.listing(11L)
        .set("status", "MISSING")
        .set("missing_since", T1)
        .set("source", "remax")
        .insert();
    long removedSibling = db.listing(11L).set("status", "REMOVED").set("removed_at", T0).insert();
    // property 12: every listing removed: probably sold
    long sold12a = db.listing(12L).set("status", "REMOVED").set("removed_at", T1).insert();
    long sold12b = db.listing(12L).set("status", "SOLD_CONFIRMED").set("removed_at", T2).insert();
    // no property: alone
    long alone = db.listing(null).set("status", "REMOVED").set("removed_at", T1).insert();
    // a relisted removal whose re-post is still active: elsewhere, and in the relisted list too
    long reposted = db.listing(13L).set("status", "REMOVED").set("removed_at", T1).insert();
    db.listing(13L).set("source", "bazos").insert();
    db.relisted(reposted);
    // a listing sold before tracking is in none of the lists
    long before =
        db.listing(null)
            .set("status", "SOLD_CONFIRMED")
            .set("removed_at", T0)
            .set("sold_before_tracking", true)
            .insert();

    MvcResult r = page();

    // property 11's older removal has a MISSING sibling too
    assertThat(model(r, "removed").rows())
        .extracting(RemovedRow::listingId)
        .containsExactlyInAnyOrder(sold12a, sold12b, alone)
        .doesNotContain(goneOnIdnes, goneAlso, removedSibling, reposted, before);
    ResultPage<RemovedRow> elsewhere = model(r, "elsewhere");
    assertThat(elsewhere.rows())
        .extracting(RemovedRow::listingId)
        .containsExactlyInAnyOrder(goneOnIdnes, goneAlso, removedSibling, reposted);
    RemovedRow row =
        elsewhere.rows().stream()
            .filter(x -> x.listingId() == goneOnIdnes)
            .findFirst()
            .orElseThrow();
    assertThat(row.elsewhere())
        .extracting(RemovedQueries.Elsewhere::listingId)
        .containsExactly(stillOnBazos);
    assertThat(row.elsewhere().getFirst().source()).isEqualTo("bazos");
    assertThat(model(r, "relisted").rows())
        .extracting(RemovedRow::listingId)
        .containsExactly(reposted);

    String html = r.getResponse().getContentAsString();
    assertThat(html)
        .contains("Still listed elsewhere")
        .contains("Still listed:")
        .contains("href=\"https://reality.bazos.cz/inzerat/1/x.php\"");
    assertThat(html.indexOf("id=\"elsewhere\"")).isGreaterThan(html.indexOf("id=\"removed\""));
    assertThat(html.indexOf("id=\"relisted\"")).isGreaterThan(html.indexOf("id=\"elsewhere\""));
  }

  @Test
  void everyListOfThePageHasItsOwnPager() throws Exception {
    db.property(1).insert();
    db.listing(1L).insert(); // keeps property 1 on the market
    for (int i = 0; i < 55; i++) {
      var t = T1.plus(Duration.ofMinutes(i));
      db.listing(null).set("status", "REMOVED").set("removed_at", t).insert();
      long relisted = db.listing(1L).set("status", "REMOVED").set("removed_at", t).insert();
      db.relisted(relisted);
    }

    MvcResult first = page();
    assertThat(model(first, "removed").total()).isEqualTo(55);
    assertThat(model(first, "elsewhere").total()).isEqualTo(55);
    assertThat(model(first, "relisted").total()).isEqualTo(55);
    assertThat(model(first, "relisted").rows()).hasSize(50);

    MvcResult second = page("rpage", "2", "epage", "2");
    assertThat(model(second, "relisted").rows()).hasSize(5);
    assertThat(model(second, "relisted").page()).isEqualTo(2);
    assertThat(model(second, "elsewhere").page()).isEqualTo(2);
    assertThat(model(second, "removed").page()).isEqualTo(1);
    assertThat(second.getResponse().getContentAsString())
        .contains("Pages of relisted listings")
        .contains("href=\"/removed?page=1&amp;epage=2&amp;rpage=1#relisted\"");
  }

  @Test
  void pagesOfFifty() throws Exception {
    for (int i = 0; i < 55; i++) {
      db.listing(null)
          .set("status", "REMOVED")
          .set("removed_at", T1.plus(Duration.ofMinutes(i)))
          .set("last_seen_at", T1)
          .insert();
    }
    assertThat(model(page(), "removed").rows()).hasSize(50);
    MvcResult second = page("page", "2");
    assertThat(model(second, "removed").rows()).hasSize(5);
    assertThat(model(second, "removed").total()).isEqualTo(55);
    assertThat(second.getResponse().getContentAsString()).contains("page 2 of 2");
    assertThat(model(page("page", "x"), "removed").page()).isEqualTo(1);
  }
}
