package cz.propertytracker.api.watchlist;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.support.FixtureLoader;
import cz.propertytracker.support.WireMockSupport;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.TestSrealityAdapter;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import cz.propertytracker.watchlist.WatchlistWireMock;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code /api/watchlist} over HTTP: token, 201 with an immediate idnes detail fetch (WireMock), 201
 * for sreality with zero requests, 409, 422, 400, GET with history, DELETE.
 */
@WatchlistIntegrationTest
class WatchlistControllerIT {

  static final String TOKEN = "test-api-token";
  static final HttpClient HTTP = HttpClient.newHttpClient();
  static final JsonMapper JSON = JsonMapper.shared();

  static final String IDNES_ID = "6b183270aaaa000000000001";
  static final String IDNES_PATH = "/detail/prodej/byt/ukazka-01/" + IDNES_ID + "/";
  static final String IDNES_URL = "https://reality.idnes.cz" + IDNES_PATH;
  static final String SREALITY_ID = "9000000006";
  static final String SREALITY_URL =
      "https://www.sreality.cz/detail/prodej/byt/3+1/ostrava-zabreh-zahradni/" + SREALITY_ID;

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired SourceRegistry registry;

  WireMockServer wm;
  TestListings db;

  @BeforeEach
  void clean() {
    db = new TestListings(jdbc);
    db.truncate();
    wm = WatchlistWireMock.server();
    wm.resetAll();
    WireMockSupport.stubAllowAllRobots(wm);
    if (registry.find("sreality").orElseThrow() instanceof TestSrealityAdapter s) {
      s.reset();
    }
  }

  HttpResponse<String> send(String method, String path, String token, String body)
      throws IOException, InterruptedException {
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    if (body != null) {
      b.header("Content-Type", "application/json");
    }
    if (token != null) {
      b.header("Authorization", "Bearer " + token);
    }
    return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  HttpResponse<String> post(String url, String note) throws IOException, InterruptedException {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("url", url);
    if (note != null) {
      body.put("note", note);
    }
    return send("POST", "/api/watchlist", TOKEN, JSON.writeValueAsString(body));
  }

  static JsonNode json(HttpResponse<String> r) {
    return JSON.readTree(r.body());
  }

  List<String> detailRequests() {
    return WireMockSupport.requests(wm).stream()
        .map(LoggedRequest::getUrl)
        .filter(u -> !u.equals("/robots.txt"))
        .toList();
  }

  int count(String sql) {
    return jdbc.sql(sql).query(Integer.class).single();
  }

  @Test
  void theMcpTokenDoesNotOpenTheApi() throws Exception {
    String body = "{\"url\":\"" + SREALITY_URL + "\"}";
    assertThat(send("POST", "/api/watchlist", "test-mcp-token", body).statusCode()).isEqualTo(401);
    assertThat(send("GET", "/api/watchlist", "test-mcp-token", null).statusCode()).isEqualTo(401);
    assertThat(send("GET", "/api/admin/runs", "test-mcp-token", null).statusCode()).isEqualTo(401);
    assertThat(count("select count(*) from watchlist")).isZero();
  }

  @Test
  void theNoteIsRedactedBeforeItIsStored() throws Exception {
    WireMockSupport.stubFixture(wm, IDNES_PATH, "idnes", "detail_flat.html");

    HttpResponse<String> r = post(IDNES_URL, "volat 603 123 456 nebo pan@example.invalid");

    assertThat(r.statusCode()).isEqualTo(201);
    String note = json(r).get("note").asString();
    assertThat(note).contains("[telefon]").contains("[e-mail]").doesNotContain("603");
    assertThat(jdbc.sql("select note from watchlist").query(String.class).single()).isEqualTo(note);
  }

  @Test
  void pastTheDailyBudgetTheEntryIsStoredWithoutAFetch() throws Exception {
    db.exhaustFetchBudget();

    HttpResponse<String> r = post(IDNES_URL, null);

    assertThat(r.statusCode()).isEqualTo(201);
    assertThat(json(r).get("detailFetch").asString())
        .isEqualTo("stored_not_refreshed: daily budget");
    assertThat(count("select count(*) from watchlist where active")).isEqualTo(1);
    assertThat(detailRequests()).isEmpty();
  }

  @Test
  void aFullWatchlistIs409AndNothingIsStored() throws Exception {
    db.fillWatchlist(200);

    HttpResponse<String> r = post(IDNES_URL, null);

    assertThat(r.statusCode()).isEqualTo(409);
    assertThat(json(r).get("error").asString()).isEqualTo("watchlist_full");
    assertThat(count("select count(*) from watchlist where active")).isEqualTo(200);
    assertThat(count("select count(*) from listing where external_id = '" + IDNES_ID + "'"))
        .isZero();
    assertThat(detailRequests()).isEmpty();
  }

  @Test
  void theBudgetCountsOnlyRealFetchesAndPersistsInTheDatabase() throws Exception {
    WireMockSupport.stubFixture(wm, IDNES_PATH, "idnes", "detail_flat.html");

    assertThat(post(IDNES_URL, null).statusCode()).isEqualTo(201); // one fetch
    assertThat(post(SREALITY_URL, null).statusCode()).isEqualTo(201); // no fetch (disabled)
    assertThat(post(IDNES_URL, null).statusCode()).isEqualTo(409); // no fetch (watched)

    assertThat(count("select coalesce(sum(fetches), 0) from watchlist_fetch_budget")).isEqualTo(1);
  }

  @Test
  void everyWatchlistPathNeedsTheToken() throws Exception {
    String body = "{\"url\":\"" + SREALITY_URL + "\"}";
    assertThat(send("POST", "/api/watchlist", null, body).statusCode()).isEqualTo(401);
    assertThat(send("POST", "/api/watchlist", "wrong", body).statusCode()).isEqualTo(401);
    assertThat(send("GET", "/api/watchlist", null, null).statusCode()).isEqualTo(401);
    assertThat(send("GET", "/api/watchlist/1", null, null).statusCode()).isEqualTo(401);
    assertThat(send("DELETE", "/api/watchlist/1", null, null).statusCode()).isEqualTo(401);
    assertThat(count("select count(*) from listing")).isZero();
    assertThat(count("select count(*) from watchlist")).isZero();
  }

  @Test
  void anIdnesUrlIsStoredAndItsDetailFetchedRightAway() throws Exception {
    WireMockSupport.stubFixture(wm, IDNES_PATH, "idnes", "detail_flat.html");

    HttpResponse<String> r = post(IDNES_URL + "?utm_source=x#foto", "  3+1 s výhledem  ");

    assertThat(r.statusCode()).isEqualTo(201);
    JsonNode b = json(r);
    long id = b.get("listingId").asLong();
    assertThat(r.headers().firstValue("Location")).contains("/api/watchlist/" + id);
    assertThat(b.get("source").asString()).isEqualTo("idnes");
    assertThat(b.get("externalId").asString()).isEqualTo(IDNES_ID);
    assertThat(b.get("url").asString()).isEqualTo(IDNES_URL);
    assertThat(b.get("propertyType").asString()).isEqualTo("FLAT");
    assertThat(b.get("disposition").asString()).isEqualTo("3+1");
    assertThat(b.get("priceCzk").asLong()).isEqualTo(6_240_000L);
    assertThat(b.get("status").asString()).isEqualTo("ACTIVE");
    assertThat(b.get("lastDetailStatus").asString()).isEqualTo("ACTIVE");
    assertThat(b.get("floorNp").asInt()).isEqualTo(5);
    assertThat(b.get("floorsTotal").asInt()).isEqualTo(6);
    assertThat(b.get("topFloor").asString()).isEqualTo("NO");
    assertThat(b.get("note").asString()).isEqualTo("3+1 s výhledem");
    assertThat(b.get("addedVia").asString()).isEqualTo("api");
    assertThat(b.get("detailFetch").asString()).isEqualTo("fetched");
    assertThat(b.get("pricePoints").asInt()).isEqualTo(1);
    assertThat(b.get("priceHistory")).hasSize(1);
    assertThat(b.get("priceHistory").get(0).get("priceCzk").asLong()).isEqualTo(6_240_000L);
    assertThat(b.get("priceHistory").get(0).get("observedAt").asString())
        .matches("\\d{4}-\\d{2}-\\d{2}T.*Z");
    assertThat(b.get("flags").isArray()).isTrue();
    assertThat(b.get("lastCheckedAt").isNull()).isFalse();

    assertThat(detailRequests()).containsExactly(IDNES_PATH);
    Map<String, Object> l =
        jdbc.sql("select * from listing where id = :id").param("id", id).query().singleRow();
    assertThat(l.get("partition_key")).isNull();
    assertThat(l.get("detail_fetched_at")).isNotNull();
    Map<String, Object> run = jdbc.sql("select * from crawl_run").query().singleRow();
    assertThat(run.get("source")).isEqualTo("idnes");
    assertThat(run.get("kind")).isEqualTo("WATCHLIST");
    assertThat(run.get("status")).isEqualTo("COMPLETE");
    assertThat(run.get("requests")).isEqualTo(1);
    assertThat(run.get("seen")).isEqualTo(1);
  }

  @Test
  void aSrealityUrlIsStoredWithZeroRequests() throws Exception {
    HttpResponse<String> r = post(SREALITY_URL, null);

    assertThat(r.statusCode()).isEqualTo(201);
    JsonNode b = json(r);
    assertThat(b.get("source").asString()).isEqualTo("sreality");
    assertThat(b.get("externalId").asString()).isEqualTo(SREALITY_ID);
    assertThat(b.get("status").asString()).isEqualTo("ACTIVE");
    assertThat(b.get("lastDetailStatus").isNull()).isTrue();
    assertThat(b.get("priceCzk").isNull()).isTrue();
    assertThat(b.get("detailFetch").asString()).startsWith("skipped:");
    assertThat(b.get("priceHistory")).isEmpty();

    assertThat(WireMockSupport.requests(wm)).isEmpty();
    if (registry.find("sreality").orElseThrow() instanceof TestSrealityAdapter s) {
      assertThat(s.detailCalls()).isEmpty();
    }
    assertThat(count("select count(*) from crawl_run")).isZero();
    assertThat(
            count(
                "select count(*) from listing where source = 'sreality'"
                    + " and partition_key is null and detail_fetched_at is null"))
        .isEqualTo(1);
  }

  @Test
  void aListingTheCrawlAlreadyHasIsReused() throws Exception {
    WireMockSupport.stubFixture(wm, IDNES_PATH, "idnes", "detail_flat.html");
    long crawled =
        db.listing("" + IDNES_ID, "source", "idnes", "url", IDNES_URL, "price_czk", 6_900_000L);

    HttpResponse<String> r = post(IDNES_URL, null);

    assertThat(r.statusCode()).isEqualTo(201);
    assertThat(json(r).get("listingId").asLong()).isEqualTo(crawled);
    assertThat(json(r).get("priceCzk").asLong()).isEqualTo(6_240_000L);
    assertThat(count("select count(*) from listing")).isEqualTo(1);
    assertThat(
            jdbc.sql("select partition_key from listing where id = :id")
                .param("id", crawled)
                .query(String.class)
                .single())
        .isEqualTo("SALE/FLAT/MSK");
  }

  @Test
  void theSameListingTwiceIs409() throws Exception {
    long id = json(post(SREALITY_URL, "first")).get("listingId").asLong();

    HttpResponse<String> again = post(SREALITY_URL + "?ref=x", "second");

    assertThat(again.statusCode()).isEqualTo(409);
    assertThat(json(again).get("error").asString()).isEqualTo("already_watched");
    assertThat(json(again).get("listingId").asLong()).isEqualTo(id);
    assertThat(
            jdbc.sql("select note from watchlist where listing_id = :id")
                .param("id", id)
                .query(String.class)
                .single())
        .isEqualTo("first");
  }

  /** R1: a rental URL was accepted and stored. */
  @Test
  void aRentalUrlIs422AndNothingIsStored() throws Exception {
    HttpResponse<String> r =
        post(
            "https://reality.idnes.cz/detail/pronajem/byt/ostrava-zabreh/6a449d8faaaa000000000056/",
            null);
    assertThat(r.statusCode()).isEqualTo(422);
    assertThat(json(r).get("error").asString()).isEqualTo("not_a_sale_listing");
    assertThat(json(r).get("message").asString()).contains("only sale listings", "rental");

    HttpResponse<String> bez =
        post(
            "https://www.bezrealitky.cz/nemovitosti-byty-domy/9000033-nabidka-pronajem-bytu-ostrava",
            null);
    assertThat(bez.statusCode()).isEqualTo(422);
    assertThat(json(bez).get("error").asString()).isEqualTo("not_a_sale_listing");

    assertThat(count("select count(*) from listing")).isZero();
    assertThat(count("select count(*) from watchlist")).isZero();
    assertThat(WireMockSupport.requests(wm)).isEmpty();
  }

  /**
   * Re-review (FIX-D): live bazos sales titled "Prodej bytu …" under a {@code pronajem-bytu-…} slug
   * were refused. The slug never decides; the page does: a sale page is watched, a rental page
   * under a sale-looking slug is refused.
   */
  @Test
  void aBazosSaleUnderARentalSlugIsWatchedTheRentalPageIsRefused() throws Exception {
    // the slug is the seller's text: the stored and fetched URL always end in x.php
    String slugPath = "/inzerat/900000025/pronajem-bytu-21-44-m-ul-habrova-trinec.php";
    String path = "/inzerat/900000025/x.php";
    WireMockSupport.stubFixture(wm, path, "bazos", "detail_900000025.html");

    HttpResponse<String> r = post("https://reality.bazos.cz" + slugPath, null);

    assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
    assertThat(json(r).get("source").asString()).isEqualTo("bazos");
    assertThat(json(r).get("lastDetailStatus").asString()).isEqualTo("ACTIVE");
    assertThat(detailRequests()).containsExactly(path);

    String rentalSlugPath = "/inzerat/900000026/prodam-byt-vhodny-k-pronajmu.php";
    String rentalPath = "/inzerat/900000026/x.php";
    String rental =
        FixtureLoader.text("bazos", "detail_900000025.html")
            .replace("900000025", "900000026")
            .replace("reality.bazos.cz/prodam/", "reality.bazos.cz/pronajmu/");
    wm.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get(rentalPath)
            .willReturn(
                com.github.tomakehurst.wiremock.client.WireMock.aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "text/html; charset=UTF-8")
                    .withBody(rental)));

    HttpResponse<String> refused = post("https://reality.bazos.cz" + rentalSlugPath, null);

    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(422);
    assertThat(json(refused).get("error").asString()).isEqualTo("not_a_sale_listing");
    assertThat(count("select count(*) from listing where external_id = '900000026'")).isZero();
    assertThat(count("select count(*) from watchlist")).isEqualTo(1);
  }

  /** R1: a URL that does not tell the offer (RE/MAX without its slug) is checked on its page. */
  @Test
  void aPageThatIsNoSaleIs422AndNothingIsStored() throws Exception {
    String rental =
        FixtureLoader.text("remax", "detail-active-900124.html")
            .replace("Prodej bytu", "Pronájem bytu")
            .replace("/reality/byty/prodej/", "/reality/byty/pronajem/");
    wm.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get("/reality/detail/900124/")
            .willReturn(
                com.github.tomakehurst.wiremock.client.WireMock.aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "text/html; charset=UTF-8")
                    .withBody(rental)));

    HttpResponse<String> r = post("https://www.remax-czech.cz/reality/detail/900124/", null);

    assertThat(r.statusCode()).isEqualTo(422);
    assertThat(json(r).get("error").asString()).isEqualTo("not_a_sale_listing");
    assertThat(json(r).get("message").asString())
        .contains("only sale listings", "not a sale listing", "Pronájem bytu");
    assertThat(detailRequests()).containsExactly("/reality/detail/900124/");
    assertThat(count("select count(*) from listing")).isZero();
    assertThat(count("select count(*) from watchlist")).isZero();
  }

  @Test
  void anUnknownSiteIs422AndABadBodyIs400() throws Exception {
    HttpResponse<String> unknown = post("https://www.example.com/detail/prodej/byt/1", null);
    assertThat(unknown.statusCode()).isEqualTo(422);
    assertThat(json(unknown).get("error").asString()).isEqualTo("unrecognized_url");
    assertThat(post("https://reality.idnes.cz/s/prodej/byty/", null).statusCode()).isEqualTo(422);
    assertThat(post("not a url", null).statusCode()).isEqualTo(422);

    assertThat(send("POST", "/api/watchlist", TOKEN, "{}").statusCode()).isEqualTo(400);
    assertThat(send("POST", "/api/watchlist", TOKEN, "{\"url\":").statusCode()).isEqualTo(400);
    assertThat(
            send(
                    "POST",
                    "/api/watchlist",
                    TOKEN,
                    "{\"url\":\"" + SREALITY_URL + "\",\"addedVia\":\"Bad Via\"}")
                .statusCode())
        .isEqualTo(400);
    assertThat(post(SREALITY_URL, "x".repeat(2001)).statusCode()).isEqualTo(400);
    assertThat(count("select count(*) from watchlist")).isZero();
    assertThat(WireMockSupport.requests(wm)).isEmpty();
  }

  @Test
  void getListsWatchedListingsWithPriceHistory() throws Exception {
    WireMockSupport.stubFixture(wm, IDNES_PATH, "idnes", "detail_flat.html");
    long idnes = json(post(IDNES_URL, null)).get("listingId").asLong();
    send(
        "POST",
        "/api/watchlist",
        TOKEN,
        "{\"url\":\"" + SREALITY_URL + "\",\"addedVia\":\"claude-session\"}");
    db.price(idnes, "2026-12-11T00:00:00Z", 5_953_000L);
    jdbc.sql("update listing set price_czk = 5953000 where id = :id").param("id", idnes).update();

    HttpResponse<String> r = send("GET", "/api/watchlist", TOKEN, null);

    assertThat(r.statusCode()).isEqualTo(200);
    JsonNode list = json(r);
    assertThat(list).hasSize(2);
    // newest first
    assertThat(list.get(0).get("source").asString()).isEqualTo("sreality");
    assertThat(list.get(0).get("addedVia").asString()).isEqualTo("claude-session");
    assertThat(list.get(0).get("priceHistory")).isEmpty();
    JsonNode i = list.get(1);
    assertThat(i.get("listingId").asLong()).isEqualTo(idnes);
    assertThat(i.get("priceCzk").asLong()).isEqualTo(5_953_000L);
    assertThat(i.get("firstPriceCzk").asLong()).isEqualTo(6_240_000L);
    assertThat(i.get("priceChangePct").decimalValue()).isEqualByComparingTo("-4.6");
    assertThat(i.get("status").asString()).isEqualTo("ACTIVE");
    assertThat(i.get("detailFetch").isNull()).isTrue();
    assertThat(i.get("priceHistory")).hasSize(2);
    assertThat(i.get("priceHistory").get(0).get("priceCzk").asLong()).isEqualTo(6_240_000L);
    assertThat(i.get("priceHistory").get(1).get("priceCzk").asLong()).isEqualTo(5_953_000L);
    assertThat(i.get("priceHistory").get(1).get("observedAt").asString())
        .isEqualTo("2026-12-11T00:00:00Z");
    assertThat(i.get("flags").get(0).asString()).isEqualTo("PRICE_DROP");

    HttpResponse<String> one = send("GET", "/api/watchlist/" + idnes, TOKEN, null);
    assertThat(one.statusCode()).isEqualTo(200);
    assertThat(json(one).get("priceHistory")).hasSize(2);
  }

  @Test
  void deleteStopsWatchingAndAPostWatchesAgain() throws Exception {
    long id = json(post(SREALITY_URL, "first")).get("listingId").asLong();

    assertThat(send("DELETE", "/api/watchlist/" + id, TOKEN, null).statusCode()).isEqualTo(204);

    assertThat(json(send("GET", "/api/watchlist", TOKEN, null))).isEmpty();
    assertThat(send("GET", "/api/watchlist/" + id, TOKEN, null).statusCode()).isEqualTo(404);
    assertThat(send("DELETE", "/api/watchlist/" + id, TOKEN, null).statusCode()).isEqualTo(404);
    assertThat(send("DELETE", "/api/watchlist/999999", TOKEN, null).statusCode()).isEqualTo(404);
    assertThat(send("DELETE", "/api/watchlist/abc", TOKEN, null).statusCode()).isEqualTo(400);
    assertThat(count("select count(*) from listing")).isEqualTo(1);

    HttpResponse<String> again = post(SREALITY_URL, "second");
    assertThat(again.statusCode()).isEqualTo(201);
    assertThat(json(again).get("listingId").asLong()).isEqualTo(id);
    assertThat(json(again).get("note").asString()).isEqualTo("second");
    assertThat(json(send("GET", "/api/watchlist", TOKEN, null))).hasSize(1);
  }
}
