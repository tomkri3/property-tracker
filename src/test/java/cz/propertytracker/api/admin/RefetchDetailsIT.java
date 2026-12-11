package cz.propertytracker.api.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import cz.propertytracker.crawl.CrawlRejectedException;
import cz.propertytracker.crawl.CrawlRunner;
import cz.propertytracker.crawl.http.DefaultPoliteHttpClient;
import cz.propertytracker.crawl.http.RequestEvent;
import cz.propertytracker.crawl.http.RobotsGuard;
import cz.propertytracker.crawl.testing.FakeAdapter;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.common.SaleOffer;
import cz.propertytracker.support.WireMockSupport;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistWireMock;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.LongStream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /api/admin/refetch-details} and {@code GET /api/admin/refetch-candidates} over HTTP:
 * the token; a damaged description repaired through the real polite client (idnes on WireMock);
 * pacing and robots.txt honoured; a disabled source refused with zero requests; the cap of 50 ids;
 * the per-source lock (409 while a crawl runs, and a crawl is BUSY while a re-fetch runs); the
 * lifecycle effects (redaction, top floor, features, REMOVED, NOT_SALE, MISSING revived); the
 * candidates heuristic on seeded text.
 */
@RefetchIntegrationTest
class RefetchDetailsIT {

  static final String TOKEN = "test-api-token";
  static final HttpClient HTTP = HttpClient.newHttpClient();
  static final JsonMapper JSON = JsonMapper.shared();

  static final String IDNES = "https://reality.idnes.cz";
  static final String FLAT_ID = "6b183270aaaa000000000001";
  static final String FLAT_PATH = "/detail/prodej/byt/ukazka-01/" + FLAT_ID + "/";
  static final String DISCOUNT_ID = "6ac4ab75aaaa000000000024";
  static final String DISCOUNT_PATH = "/detail/prodej/byt/ukazka-05/" + DISCOUNT_ID + "/";
  static final String HOUSE_ID = "6b17c840aaaa000000000032";
  static final String HOUSE_PATH = "/detail/prodej/dum/ukazka-09/" + HOUSE_ID + "/";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired RobotsGuard robots;
  @Autowired DefaultPoliteHttpClient http;
  @Autowired CrawlRunner runner;

  @Autowired
  @Qualifier("fakeAdapter")
  FakeAdapter fake;

  @Autowired
  @Qualifier("fakeDisabledAdapter")
  FakeAdapter fakeOff;

  TestListings db;
  WireMockServer wm;
  final List<RequestEvent> events = Collections.synchronizedList(new ArrayList<>());
  final Consumer<RequestEvent> listener = events::add;

  @BeforeEach
  void setUp() {
    db = new TestListings(jdbc);
    db.truncate();
    wm = WatchlistWireMock.server();
    wm.resetAll();
    robots.clear();
    fake.reset();
    fakeOff.reset();
    events.clear();
    http.addListener(listener);
  }

  @AfterEach
  void tearDown() {
    http.removeListener(listener);
  }

  // --- helpers ----------------------------------------------------------------------------------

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

  HttpResponse<String> refetch(List<Long> ids, String reason)
      throws IOException, InterruptedException {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("listingIds", ids);
    body.put("reason", reason);
    return send("POST", "/api/admin/refetch-details", TOKEN, JSON.writeValueAsString(body));
  }

  JsonNode ok(HttpResponse<String> r) {
    assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    return JSON.readTree(r.body());
  }

  static JsonNode result(JsonNode report, long id) {
    return StreamSupport.stream(report.get("results").spliterator(), false)
        .filter(n -> n.get("listingId").asLong() == id)
        .findFirst()
        .orElseThrow();
  }

  List<Long> candidates() throws IOException, InterruptedException {
    JsonNode body =
        ok(send("GET", "/api/admin/refetch-candidates?reason=redaction-damage", TOKEN, null));
    assertThat(body.get("reason").asString()).isEqualTo("redaction-damage");
    List<Long> ids =
        StreamSupport.stream(body.get("listingIds").spliterator(), false)
            .map(JsonNode::asLong)
            .toList();
    assertThat(body.get("count").asInt()).isEqualTo(ids.size());
    return ids;
  }

  long idnes(String externalId, String path, String type) {
    return db.listing(
        externalId,
        "source",
        "idnes",
        "url",
        IDNES + path,
        "property_type",
        type,
        "partition_key",
        "SALE/" + type + "/MSK",
        "price_czk",
        6_900_000L,
        "top_floor",
        null,
        "top_floor_evidence",
        null,
        "floor_np",
        null,
        "floors_total",
        null);
  }

  void detail(long listingId, String description) {
    jdbc.sql(
            "insert into listing_detail (listing_id, fetched_at, payload, description_text)"
                + " values (:id, '2026-12-01T10:00:00Z', '{}'::jsonb, :text)")
        .param("id", listingId)
        .param("text", description)
        .update();
  }

  String description(long listingId) {
    return jdbc.sql("select description_text from listing_detail where listing_id = :id")
        .param("id", listingId)
        .query(String.class)
        .single();
  }

  Map<String, Object> listing(long id) {
    return jdbc.sql("select * from listing where id = :id").param("id", id).query().singleRow();
  }

  int count(String sql) {
    return jdbc.sql(sql).query(Integer.class).single();
  }

  List<String> wireMockUrls() {
    return WireMockSupport.requests(wm).stream().map(LoggedRequest::getUrl).toList();
  }

  // --- tests ------------------------------------------------------------------------------------

  @Test
  void bothPathsNeedTheToken() throws Exception {
    String body = "{\"listingIds\":[1],\"reason\":\"x\"}";
    assertThat(send("POST", "/api/admin/refetch-details", null, body).statusCode()).isEqualTo(401);
    assertThat(send("POST", "/api/admin/refetch-details", "wrong", body).statusCode())
        .isEqualTo(401);
    assertThat(
            send("GET", "/api/admin/refetch-candidates?reason=redaction-damage", null, null)
                .statusCode())
        .isEqualTo(401);
    assertThat(count("select count(*) from crawl_run")).isZero();
  }

  @Test
  void aDamagedDescriptionIsRepairedThroughThePoliteClient() throws Exception {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubFixture(wm, FLAT_PATH, "idnes", "detail_flat.html");
    long damaged = idnes(FLAT_ID, FLAT_PATH, "FLAT");
    detail(damaged, "Prodej bytu 3+1.\nKontakt:\n[jméno] zakázky: 17");
    long clean = db.listing("clean");
    detail(clean, "Kontaktujte makléře [jméno], tel. [telefon].");
    long fileNumber = db.listing("ins");
    detail(fileNumber, "Prodej mimo dražbu, INS [telefon]/2023.");

    assertThat(candidates()).containsExactly(damaged, fileNumber);

    JsonNode report = ok(refetch(List.of(damaged), "redaction-damage"));

    assertThat(report.get("reason").asString()).isEqualTo("redaction-damage");
    assertThat(report.get("requested").asInt()).isEqualTo(1);
    assertThat(report.get("requests").asInt()).isEqualTo(1);
    JsonNode r = result(report, damaged);
    assertThat(r.get("source").asString()).isEqualTo("idnes");
    assertThat(r.get("outcome").asString()).isEqualTo("FETCHED");
    assertThat(r.get("result").asString()).isEqualTo("ACTIVE");
    assertThat(r.get("statusBefore").asString()).isEqualTo("ACTIVE");
    assertThat(r.get("statusAfter").asString()).isEqualTo("ACTIVE");
    assertThat(r.get("lastDetailStatus").asString()).isEqualTo("ACTIVE");
    assertThat(r.get("changed").asBoolean()).isTrue();
    assertThat(r.get("descriptionChanged").asBoolean()).isTrue();
    JsonNode run = report.get("runs").get(0);
    assertThat(run.get("source").asString()).isEqualTo("idnes");
    assertThat(run.get("status").asString()).isEqualTo("COMPLETE");
    assertThat(run.get("attempted").asInt()).isEqualTo(1);
    assertThat(run.get("requests").asInt()).isEqualTo(1);

    assertThat(description(damaged))
        .startsWith("Prodej bytu 3+1 os.vl. Ostrava - Moravská Ostrava")
        .doesNotContain("[jméno] zakázky");
    Map<String, Object> l = listing(damaged);
    assertThat(l.get("price_czk")).isEqualTo(6_240_000L);
    assertThat(l.get("floor_np")).isEqualTo(5);
    assertThat(l.get("top_floor")).isEqualTo("NO");
    assertThat(l.get("last_detail_status")).isEqualTo("ACTIVE");
    assertThat(l.get("energy_class")).isNotNull();
    assertThat(count("select count(*) from listing_price where listing_id = " + damaged))
        .isEqualTo(1);
    // P2-INT: the re-fetch ends with P2-A's incremental property matching
    assertThat(l.get("property_id")).isNotNull();
    assertThat(count("select count(*) from property_match where listing_id = " + damaged))
        .isEqualTo(1);

    Map<String, Object> crawlRun = jdbc.sql("select * from crawl_run").query().singleRow();
    assertThat(crawlRun.get("source")).isEqualTo("idnes");
    assertThat(crawlRun.get("kind")).isEqualTo("DETAIL");
    assertThat(crawlRun.get("mode")).isNull();
    assertThat(crawlRun.get("partition")).isNull();
    assertThat(crawlRun.get("status")).isEqualTo("COMPLETE");
    assertThat(crawlRun.get("requests")).isEqualTo(1);
    assertThat(crawlRun.get("seen")).isEqualTo(1);
    assertThat(crawlRun.get("items_scanned")).isEqualTo(1);
    assertThat(crawlRun.get("finished_at")).isNotNull();

    assertThat(wireMockUrls()).containsExactlyInAnyOrder("/robots.txt", FLAT_PATH);
    // repaired: no longer a candidate
    assertThat(candidates()).containsExactly(fileNumber);
  }

  @Test
  void pacingAndRobotsTxtAreHonoured() throws Exception {
    WireMockSupport.stubRobots(wm, "User-agent: *\nDisallow: /detail/prodej/dum/\n");
    WireMockSupport.stubFixture(wm, FLAT_PATH, "idnes", "detail_flat.html");
    WireMockSupport.stubFixture(wm, DISCOUNT_PATH, "idnes", "detail_flat_discount.html");
    WireMockSupport.stubFixture(wm, HOUSE_PATH, "idnes", "detail_house.html");
    long flat = idnes(FLAT_ID, FLAT_PATH, "FLAT");
    long house = idnes(HOUSE_ID, HOUSE_PATH, "HOUSE");
    long discount = idnes(DISCOUNT_ID, DISCOUNT_PATH, "FLAT");

    JsonNode report = ok(refetch(List.of(flat, house, discount), "pacing test"));

    assertThat(result(report, flat).get("outcome").asString()).isEqualTo("FETCHED");
    assertThat(result(report, discount).get("outcome").asString()).isEqualTo("FETCHED");
    JsonNode refused = result(report, house);
    assertThat(refused.get("outcome").asString()).isEqualTo("ERROR");
    assertThat(refused.get("result").asString()).isEqualTo("ERROR");
    assertThat(refused.get("message").asString()).startsWith("robots-disallowed");
    assertThat(refused.get("statusAfter").asString()).isEqualTo("ACTIVE");
    assertThat(listing(house).get("last_detail_status")).isEqualTo("ERROR");
    // results keep the request order
    assertThat(
            StreamSupport.stream(report.get("results").spliterator(), false)
                .map(n -> n.get("listingId").asLong())
                .toList())
        .containsExactly(flat, house, discount);

    // robots.txt once, the two allowed pages, never the disallowed one
    assertThat(wireMockUrls()).containsExactlyInAnyOrder("/robots.txt", FLAT_PATH, DISCOUNT_PATH);
    JsonNode run = report.get("runs").get(0);
    assertThat(run.get("status").asString()).isEqualTo("PARTIAL");
    assertThat(run.get("incompleteReason").asString()).isEqualTo("detail-errors: 1");
    assertThat(run.get("requests").asInt()).isEqualTo(2);

    // every request to the host starts at least min-delay after the previous one ended
    List<RequestEvent> sent;
    synchronized (events) {
      sent =
          events.stream()
              .filter(e -> e.source().equals("idnes"))
              .sorted(Comparator.comparingLong(RequestEvent::startNanos))
              .toList();
    }
    assertThat(sent).hasSize(3);
    assertThat(sent.getFirst().robots()).isTrue();
    for (int i = 1; i < sent.size(); i++) {
      long gapMs = (sent.get(i).startNanos() - sent.get(i - 1).endNanos()) / 1_000_000;
      assertThat(gapMs).isGreaterThanOrEqualTo(RefetchIntegrationTest.MIN_DELAY_MS);
    }
  }

  @Test
  void aDisabledSourceIsRefusedWithZeroRequests() throws Exception {
    long off = db.listing("off-1", "source", "fakeoff");
    long sreality =
        db.listing(
            "9000000006",
            "source",
            "sreality",
            "url",
            "https://www.sreality.cz/detail/prodej/byt/3+1/x/9000000006",
            "partition_key",
            null);
    long noAdapter = db.listing("n-1", "source", "nosuch");

    JsonNode report = ok(refetch(List.of(off, sreality, noAdapter, 999_999L), "disabled"));

    assertThat(result(report, off).get("outcome").asString()).isEqualTo("REFUSED");
    assertThat(result(report, off).get("message").asString()).contains("disabled");
    assertThat(result(report, sreality).get("outcome").asString()).isEqualTo("REFUSED");
    assertThat(result(report, noAdapter).get("outcome").asString()).isEqualTo("REFUSED");
    assertThat(result(report, noAdapter).get("message").asString()).contains("no adapter");
    assertThat(result(report, 999_999L).get("outcome").asString()).isEqualTo("UNKNOWN_LISTING");
    assertThat(report.get("runs").size()).isZero();
    assertThat(report.get("requests").asInt()).isZero();
    assertThat(fakeOff.detailCalls()).isEmpty();
    assertThat(WireMockSupport.requests(wm)).isEmpty();
    assertThat(events).isEmpty();
    assertThat(count("select count(*) from crawl_run")).isZero();
    assertThat(listing(off).get("last_detail_status")).isNull();
  }

  @Test
  void atMostFiftyIdsAndAReasonAreRequired() throws Exception {
    List<Long> fiftyOne = LongStream.rangeClosed(1, 51).boxed().toList();
    HttpResponse<String> tooMany = refetch(fiftyOne, "too many");
    assertThat(tooMany.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(tooMany.body()).get("message").asString()).contains("at most 50");
    assertThat(refetch(List.of(), "none").statusCode()).isEqualTo(400);
    assertThat(refetch(List.of(1L), null).statusCode()).isEqualTo(400);
    assertThat(refetch(List.of(1L), "  ").statusCode()).isEqualTo(400);
    assertThat(refetch(List.of(1L), "x".repeat(201)).statusCode()).isEqualTo(400);
    assertThat(send("POST", "/api/admin/refetch-details", TOKEN, null).statusCode()).isEqualTo(400);
    assertThat(
            send("POST", "/api/admin/refetch-details", TOKEN, "{\"listingIds\":\"x\"}")
                .statusCode())
        .isEqualTo(400);
    assertThat(
            send("GET", "/api/admin/refetch-candidates?reason=everything", TOKEN, null)
                .statusCode())
        .isEqualTo(400);
    assertThat(send("GET", "/api/admin/refetch-candidates", TOKEN, null).statusCode())
        .isEqualTo(400);
    assertThat(count("select count(*) from crawl_run")).isZero();

    // fifty is allowed; duplicates count once
    List<Long> fifty = LongStream.rangeClosed(1, 50).boxed().toList();
    JsonNode report = ok(refetch(fifty, "fifty unknown ids"));
    assertThat(report.get("requested").asInt()).isEqualTo(50);
    assertThat(report.get("results").size()).isEqualTo(50);
    JsonNode duplicates = ok(refetch(List.of(7L, 7L, 7L), "duplicates"));
    assertThat(duplicates.get("requested").asInt()).isEqualTo(1);
  }

  @Test
  void aRunningCrawlOfTheSourceAnswers409AndViceVersa() throws Exception {
    long id = db.listing("f-1", "source", "fake");
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    fake.onCrawl((p, m, ctx, sink) -> {
      entered.countDown();
      try {
        release.await(20, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });
    CrawlRunner.StartedRun crawl = runner.start("fake", CrawlMode.FULL, 0);
    assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

    HttpResponse<String> busy = refetch(List.of(id), "while crawling");
    assertThat(busy.statusCode()).isEqualTo(409);
    assertThat(JSON.readTree(busy.body()).get("error").asString()).isEqualTo("busy");
    assertThat(fake.detailCalls()).isEmpty();
    assertThat(count("select count(*) from crawl_run where kind = 'DETAIL'")).isZero();

    release.countDown();
    crawl.completion().get(20, TimeUnit.SECONDS);
    fake.reset();

    // and a crawl cannot start while a re-fetch of the source runs
    CountDownLatch inDetail = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    fake.onDetail((ref, ctx) -> {
      inDetail.countDown();
      try {
        finish.await(20, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return new DetailResult.Error("fake: still not scripted", null);
    });
    CompletableFuture<HttpResponse<String>> running =
        CompletableFuture.supplyAsync(() -> {
          try {
            return refetch(List.of(id), "lock test");
          } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
          }
        });
    assertThat(inDetail.await(10, TimeUnit.SECONDS)).isTrue();
    assertThatThrownBy(() -> runner.start("fake", CrawlMode.FULL, 0))
        .isInstanceOfSatisfying(
            CrawlRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(CrawlRejectedException.Reason.BUSY));
    finish.countDown();
    JsonNode report = ok(running.get(20, TimeUnit.SECONDS));
    assertThat(result(report, id).get("outcome").asString()).isEqualTo("ERROR");
    assertThat(runner.isBusy("fake")).isFalse();
  }

  @Test
  void theLifecycleAppliesTheResults() throws Exception {
    long active = db.listing("f-active", "source", "fake", "price_czk", 3_000_000L);
    long gone = db.listing("f-gone", "source", "fake");
    long rental = db.listing("f-rental", "source", "fake");
    long missing =
        db.listing(
            "f-missing",
            "source",
            "fake",
            "status",
            "MISSING",
            "missing_since",
            "2026-12-02T10:00:00Z");
    fake.onDetail((ref, ctx) ->
        switch (ref.externalId()) {
          case "f-active" ->
              new DetailResult.Active(
                  new ListingDetail(
                          ListingSummary.builder(ref.externalId(), ref.url(), ref.type())
                              .price(Price.of(2_800_000))
                              .build(),
                          6,
                          6,
                          null,
                          "Prostorný byt. Volejte 777 123 456.",
                          null,
                          null)
                      .withFeatures(
                          BuildingFeatures.builder()
                              .heating(
                                  Set.of(BuildingFeatures.Heating.GAS),
                                  "plynový kotel",
                                  BuildingFeatures.Evidence.FIELD)
                              .build()));
          case "f-gone" ->
              new DetailResult.Inactive(
                  LocalDate.parse("2026-12-05"), RemovalEvidence.IDNES_INACTIVE_PAGE);
          case "f-rental" -> SaleOffer.notASale("pronájem");
          case "f-missing" ->
              new DetailResult.Active(
                  new ListingDetail(
                      ListingSummary.builder(ref.externalId(), ref.url(), ref.type()).build(),
                      null,
                      null,
                      null,
                      null,
                      null,
                      null));
          default -> new DetailResult.Error("unexpected", null);
        });

    JsonNode report = ok(refetch(List.of(active, gone, rental, missing), "lifecycle"));

    JsonNode a = result(report, active);
    assertThat(a.get("outcome").asString()).isEqualTo("FETCHED");
    assertThat(a.get("changed").asBoolean()).isTrue();
    assertThat(a.get("descriptionChanged").asBoolean()).isTrue();
    Map<String, Object> l = listing(active);
    assertThat(l.get("price_czk")).isEqualTo(2_800_000L);
    assertThat(l.get("top_floor")).isEqualTo("YES");
    assertThat(l.get("heating_evidence")).isEqualTo("field");
    assertThat(description(active)).contains("[telefon]").doesNotContain("777");

    JsonNode g = result(report, gone);
    assertThat(g.get("result").asString()).isEqualTo("INACTIVE");
    assertThat(g.get("statusBefore").asString()).isEqualTo("ACTIVE");
    assertThat(g.get("statusAfter").asString()).isEqualTo("REMOVED");
    assertThat(listing(gone).get("removal_evidence")).isEqualTo("idnes_inactive_page");

    JsonNode r = result(report, rental);
    assertThat(r.get("outcome").asString()).isEqualTo("NOT_SALE");
    assertThat(r.get("lastDetailStatus").asString()).isEqualTo("NOT_SALE");
    assertThat(listing(rental).get("detail_fetched_at")).isNotNull();

    JsonNode m = result(report, missing);
    assertThat(m.get("statusBefore").asString()).isEqualTo("MISSING");
    assertThat(m.get("statusAfter").asString()).isEqualTo("ACTIVE");
    assertThat(listing(missing).get("missing_since")).isNull();

    JsonNode run = report.get("runs").get(0);
    assertThat(run.get("source").asString()).isEqualTo("fake");
    assertThat(run.get("status").asString()).isEqualTo("COMPLETE"); // NOT_SALE is no error
    assertThat(run.get("applied").asInt()).isEqualTo(4);
    assertThat(fake.detailCalls()).hasSize(4);
  }
}
