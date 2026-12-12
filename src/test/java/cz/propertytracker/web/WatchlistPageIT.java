package cz.propertytracker.web;

import static cz.propertytracker.web.WebFixtures.T0;
import static cz.propertytracker.web.WebFixtures.T1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.WireMockServer;
import cz.propertytracker.support.WireMockSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * {@code /watchlist}: add by URL through {@code WatchlistService} (201 with the page read from
 * WireMock, 409, 422 not a sale, 422 unknown site, 201 stored without a request for sreality, 400),
 * the list with sparklines and property links, note editing, removal, escaping.
 */
@WebUiTest
class WatchlistPageIT {

  static final String IDNES_ID = "6b183270aaaa000000000001";
  static final String IDNES_PATH = "/detail/prodej/byt/ukazka-01/" + IDNES_ID + "/";
  static final String IDNES_URL = "https://reality.idnes.cz" + IDNES_PATH;
  static final String IDNES_RENTAL =
      "https://reality.idnes.cz/detail/pronajem/byt/ukazka-01/6b183270c3d9e3022403d0c6/";
  static final String SREALITY_URL =
      "https://www.sreality.cz/detail/prodej/byt/3+1/ostrava-zabreh-zahradni/9000000006";
  static final String XSS = "<script>alert(1)</script>";

  @Autowired MockMvc mvc;
  @Autowired JdbcClient jdbc;
  WebFixtures db;
  WireMockServer wm;

  @BeforeEach
  void clean() {
    db = new WebFixtures(jdbc);
    db.truncate();
    wm = WebUiTestDatabase.wireMock();
    wm.resetAll();
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubFixture(wm, IDNES_PATH, "idnes", "detail_flat.html");
  }

  Flash add(String url, String note) throws Exception {
    MvcResult r =
        mvc.perform(
                post("/watchlist")
                    .param("url", url)
                    .param("note", note)
                    .with(user("test-user"))
                    .with(csrf()))
            .andExpect(redirectedUrl("/watchlist"))
            .andReturn();
    return (Flash) r.getFlashMap().get(Flash.ATTRIBUTE);
  }

  long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }

  @Test
  void aSupportedUrlIsAddedAndItsPageReadRightAway201() throws Exception {
    Flash f = add(IDNES_URL + "?utm_source=x", "3+1 s výhledem");
    assertThat(f.kind()).isEqualTo("ok");
    assertThat(f.code()).isEqualTo("201");
    assertThat(f.text()).startsWith("Added to the watchlist: ").endsWith("Its page was read now.");
    assertThat(
            jdbc.sql("select added_via || '/' || note from watchlist where active")
                .query(String.class)
                .list())
        .containsExactly("web/3+1 s výhledem");
    assertThat(jdbc.sql("select external_id from listing").query(String.class).list())
        .containsExactly(IDNES_ID);
  }

  @Test
  void theNoteIsRedactedWhenAddedAndWhenEdited() throws Exception {
    add(IDNES_URL, "volat 603 123 456");
    assertThat(jdbc.sql("select note from watchlist").query(String.class).single())
        .contains("[telefon]")
        .doesNotContain("603");

    long id = jdbc.sql("select listing_id from watchlist").query(Long.class).single();
    mvc.perform(
            post("/watchlist/" + id + "/note")
                .param("note", "napsat pan@example.invalid")
                .with(user("test-user"))
                .with(csrf()))
        .andExpect(redirectedUrl("/watchlist"));
    assertThat(jdbc.sql("select note from watchlist").query(String.class).single())
        .contains("[e-mail]")
        .doesNotContain("example.com");

    mvc.perform(get("/watchlist").with(user("test-user")))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .string(org.hamcrest.Matchers.containsString("replaced")));
  }

  @Test
  void pastTheDailyBudgetTheFlashSaysStoredNotRefreshed() throws Exception {
    jdbc.sql(
            "insert into watchlist_fetch_budget (day, fetches)"
                + " select d::date, 1000 from generate_series(current_date - 2, current_date + 2,"
                + " interval '1 day') d")
        .update();
    wm.resetRequests();

    Flash f = add(IDNES_URL, null);

    assertThat(f.kind()).isEqualTo("info");
    assertThat(f.code()).isEqualTo("201");
    assertThat(f.text())
        .startsWith("Stored, not refreshed: ")
        .contains("stored_not_refreshed: daily budget");
    assertThat(count("select count(*) from watchlist where active")).isEqualTo(1);
    assertThat(WireMockSupport.requests(wm)).isEmpty();
  }

  @Test
  void aFullWatchlistIs409() throws Exception {
    for (int i = 0; i < 200; i++) {
      long id = db.listing(null).set("external_id", "f" + i).insert();
      jdbc.sql(
              "insert into watchlist (listing_id, added_at, added_via, active)"
                  + " values (:id, now(), 'web', true)")
          .param("id", id)
          .update();
    }
    Flash f = add(IDNES_URL, null);
    assertThat(f.kind()).isEqualTo("error");
    assertThat(f.code()).isEqualTo("409 watchlist_full");
    assertThat(count("select count(*) from watchlist")).isEqualTo(200);
  }

  @Test
  void aListingAlreadyWatchedIs409() throws Exception {
    add(IDNES_URL, null);
    Flash f = add(IDNES_URL, null);
    assertThat(f.kind()).isEqualTo("info");
    assertThat(f.code()).isEqualTo("409");
    assertThat(f.text()).startsWith("Already on the watchlist");
    assertThat(count("select count(*) from watchlist")).isEqualTo(1);
  }

  @Test
  void aRentalIs422NotASaleAndNothingIsStored() throws Exception {
    Flash f = add(IDNES_RENTAL, null);
    assertThat(f.kind()).isEqualTo("error");
    assertThat(f.code()).isEqualTo("422 not_a_sale_listing");
    assertThat(f.text()).contains("only listings for sale");
    assertThat(count("select count(*) from listing")).isZero();
    assertThat(count("select count(*) from watchlist")).isZero();
  }

  @Test
  void anUnknownSiteIs422() throws Exception {
    Flash f = add("https://example.com/listing/1", null);
    assertThat(f.code()).isEqualTo("422 unrecognized_url");
    assertThat(f.text()).startsWith("Unknown site or not a listing URL");
    assertThat(add("not a url at all", null).code()).isEqualTo("422 unrecognized_url");
    assertThat(count("select count(*) from listing")).isZero();
  }

  @Test
  void sRealityIsStoredButNotRefreshedWithoutARequest() throws Exception {
    wm.resetRequests();
    Flash f = add(SREALITY_URL, null);
    assertThat(f.kind()).isEqualTo("info");
    assertThat(f.code()).isEqualTo("201");
    assertThat(f.text()).startsWith("Stored, not refreshed: ").contains("sreality");
    assertThat(count("select count(*) from watchlist where active")).isEqualTo(1);
    assertThat(WireMockSupport.requests(wm)).isEmpty();
  }

  @Test
  void aMissingUrlIs400() throws Exception {
    Flash f = add("  ", null);
    assertThat(f.code()).isEqualTo("400");
    assertThat(f.kind()).isEqualTo("error");
  }

  @Test
  void theMessageIsShownAfterTheRedirect() throws Exception {
    String html =
        mvc.perform(
                get("/watchlist")
                    .flashAttr(Flash.ATTRIBUTE, new Flash("error", "409", XSS))
                    .with(user("test-user")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(html)
        .contains("<strong>409</strong>")
        .contains("&lt;script&gt;alert(1)&lt;/script&gt;");
    assertThat(html).doesNotContain(XSS);
  }

  @Test
  void theListShowsSparklinesPropertyLinksAndEscapedText() throws Exception {
    db.property(42).insert();
    long id =
        db.listing(42L).set("title", XSS + " Prodej bytu").set("price_czk", 5_500_000L).insert();
    db.price(id, T0, 6_000_000L);
    db.price(id, T1, 5_500_000L);
    db.watch(id, "zavolat <b>makléři</b>");
    long other = db.listing(null).set("title", "Prodej domu").insert();
    db.watch(other, null);

    String html =
        mvc.perform(get("/watchlist").with(user("test-user")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(html)
        .contains("href=\"/property/42\"")
        .contains("&lt;script&gt;alert(1)&lt;/script&gt; Prodej bytu")
        .contains("value=\"zavolat &lt;b&gt;makléři&lt;/b&gt;\"")
        .contains("class=\"spark down\"")
        .contains("<polyline points=\"")
        .contains("−8.3 %")
        .contains("Prodej domu")
        .doesNotContain(XSS)
        .doesNotContain("<b>makléři</b>");
  }

  @Test
  void aNoteCanBeEditedAndCleared() throws Exception {
    long id = db.listing(null).insert();
    db.watch(id, "old");

    mvc.perform(
            post("/watchlist/" + id + "/note")
                .param("note", "  new note ")
                .with(user("test-user"))
                .with(csrf()))
        .andExpect(redirectedUrl("/watchlist"));
    assertThat(note(id)).isEqualTo("new note");

    mvc.perform(
            post("/watchlist/" + id + "/note")
                .param("note", "")
                .with(user("test-user"))
                .with(csrf()))
        .andExpect(redirectedUrl("/watchlist"));
    assertThat(note(id)).isNull();

    MvcResult tooLong =
        mvc.perform(
                post("/watchlist/" + id + "/note")
                    .param("note", "x".repeat(2001))
                    .with(user("test-user"))
                    .with(csrf()))
            .andReturn();
    assertThat(((Flash) tooLong.getFlashMap().get(Flash.ATTRIBUTE)).kind()).isEqualTo("error");
    assertThat(note(id)).isNull();

    MvcResult unknown =
        mvc.perform(
                post("/watchlist/999999/note")
                    .param("note", "x")
                    .with(user("test-user"))
                    .with(csrf()))
            .andReturn();
    assertThat(((Flash) unknown.getFlashMap().get(Flash.ATTRIBUTE)).text())
        .isEqualTo("That listing is not on the watchlist.");
  }

  @Test
  void removeEndsTheWatch() throws Exception {
    long id = db.listing(null).insert();
    db.watch(id, null);
    MvcResult r =
        mvc.perform(post("/watchlist/" + id + "/remove").with(user("test-user")).with(csrf()))
            .andExpect(redirectedUrl("/watchlist"))
            .andReturn();
    assertThat(r.getFlashMap().get(Flash.ATTRIBUTE))
        .isEqualTo(Flash.ok("Removed from the watchlist."));
    assertThat(count("select count(*) from watchlist where active")).isZero();

    MvcResult again =
        mvc.perform(post("/watchlist/" + id + "/remove").with(user("test-user")).with(csrf()))
            .andReturn();
    assertThat(((Flash) again.getFlashMap().get(Flash.ATTRIBUTE)).kind()).isEqualTo("error");
  }

  String note(long id) {
    return jdbc.sql("select note from watchlist where listing_id = :id")
        .param("id", id)
        .query((rs, n) -> rs.getString(1))
        .list()
        .getFirst();
  }
}
