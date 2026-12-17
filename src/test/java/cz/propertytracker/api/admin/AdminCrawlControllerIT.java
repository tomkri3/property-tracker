package cz.propertytracker.api.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.FakeAdapter;
import cz.propertytracker.source.CrawlResult;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The admin API over HTTP: token, 202, 409, 400 and the run listing. */
@CrawlIntegrationTest
class AdminCrawlControllerIT {

  static final String TOKEN = "test-api-token";
  static final HttpClient HTTP = HttpClient.newHttpClient();
  static final JsonMapper JSON = JsonMapper.shared();

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  @Autowired
  @Qualifier("fakeAdapter")
  FakeAdapter fake;

  @BeforeEach
  void clean() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, watchlist, crawl_run restart identity cascade")
        .update();
    fake.reset();
  }

  HttpResponse<String> send(String method, String path, String token)
      throws IOException, InterruptedException {
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .method(method, HttpRequest.BodyPublishers.noBody());
    if (token != null) {
      b.header("Authorization", "Bearer " + token);
    }
    return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  JsonNode json(HttpResponse<String> r) {
    return JSON.readTree(r.body());
  }

  void awaitFinished(long runId) {
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() ->
            !"RUNNING"
                .equals(
                    json(send("GET", "/api/admin/runs/" + runId, TOKEN)).get("status").asString()));
  }

  @Test
  void everyAdminPathNeedsTheToken() throws Exception {
    assertThat(send("POST", "/api/admin/crawl?source=fake", null).statusCode()).isEqualTo(401);
    assertThat(send("POST", "/api/admin/crawl?source=fake", "wrong").statusCode()).isEqualTo(401);
    assertThat(send("GET", "/api/admin/runs", null).statusCode()).isEqualTo(401);
    assertThat(send("GET", "/api/admin/runs/1", null).statusCode()).isEqualTo(401);
    assertThat(jdbc.sql("select count(*) from crawl_run").query(Integer.class).single()).isZero();
  }

  @Test
  void startingACrawlAnswers202WithTheRunIds() throws Exception {
    HttpResponse<String> r =
        send("POST", "/api/admin/crawl?source=fake&mode=full&detailCap=3", TOKEN);

    assertThat(r.statusCode()).isEqualTo(202);
    JsonNode body = json(r);
    assertThat(body.get("source").asString()).isEqualTo("fake");
    assertThat(body.get("mode").asString()).isEqualTo("FULL");
    assertThat(body.get("detailCap").asInt()).isEqualTo(3);
    assertThat(body.get("runIds").size()).isEqualTo(2);
    long first = body.get("runIds").get(0).asLong();
    awaitFinished(first);
    awaitFinished(body.get("runIds").get(1).asLong());

    JsonNode run = json(send("GET", "/api/admin/runs/" + first, TOKEN));
    assertThat(run.get("status").asString()).isEqualTo("COMPLETE");
    assertThat(run.get("partition").asString()).isEqualTo("SALE/FLAT/MSK");
    assertThat(run.get("kind").asString()).isEqualTo("FULL");

    JsonNode runs = json(send("GET", "/api/admin/runs?limit=1", TOKEN));
    assertThat(runs.isArray()).isTrue();
    assertThat(runs.size()).isEqualTo(1);
    assertThat(json(send("GET", "/api/admin/runs", TOKEN)).size()).isEqualTo(2);
  }

  @Test
  void theModeDefaultsToFull() throws Exception {
    HttpResponse<String> r = send("POST", "/api/admin/crawl?source=fake", TOKEN);
    assertThat(r.statusCode()).isEqualTo(202);
    assertThat(json(r).get("mode").asString()).isEqualTo("FULL");
    json(r).get("runIds").forEach(id -> awaitFinished(id.asLong()));
  }

  @Test
  void aBusySourceAnswers409() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch entered = new CountDownLatch(1);
    fake.onCrawl((p, m, ctx, sink) -> {
      entered.countDown();
      try {
        release.await(20, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });
    HttpResponse<String> first = send("POST", "/api/admin/crawl?source=fake&detailCap=0", TOKEN);
    assertThat(first.statusCode()).isEqualTo(202);
    assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

    HttpResponse<String> second = send("POST", "/api/admin/crawl?source=fake&mode=NEWEST", TOKEN);
    assertThat(second.statusCode()).isEqualTo(409);
    assertThat(json(second).get("error").asString()).isEqualTo("busy");

    release.countDown();
    json(first).get("runIds").forEach(id -> awaitFinished(id.asLong()));
  }

  @Test
  void badRequestsAnswer400() throws Exception {
    assertThat(send("POST", "/api/admin/crawl?source=nope", TOKEN).statusCode()).isEqualTo(400);
    HttpResponse<String> disabled = send("POST", "/api/admin/crawl?source=fakeoff", TOKEN);
    assertThat(disabled.statusCode()).isEqualTo(400);
    assertThat(json(disabled).get("error").asString()).isEqualTo("source_disabled");
    HttpResponse<String> unsupported =
        send("POST", "/api/admin/crawl?source=fakefull&mode=RECONCILE", TOKEN);
    assertThat(unsupported.statusCode()).isEqualTo(400);
    assertThat(json(unsupported).get("error").asString()).isEqualTo("unsupported_mode");
    assertThat(send("POST", "/api/admin/crawl?source=fake&mode=SIDEWAYS", TOKEN).statusCode())
        .isEqualTo(400);
    assertThat(send("POST", "/api/admin/crawl?source=fake&detailCap=-1", TOKEN).statusCode())
        .isEqualTo(400);
    assertThat(send("POST", "/api/admin/crawl?source=fake&detailCap=x", TOKEN).statusCode())
        .isEqualTo(400);
    assertThat(send("POST", "/api/admin/crawl", TOKEN).statusCode()).isEqualTo(400);
    assertThat(send("POST", "/api/admin/crawl?source=sreality", TOKEN).statusCode()).isEqualTo(400);
    assertThat(jdbc.sql("select count(*) from crawl_run").query(Integer.class).single()).isZero();
  }

  @Test
  void anUnknownRunIs404() throws Exception {
    assertThat(send("GET", "/api/admin/runs/999999", TOKEN).statusCode()).isEqualTo(404);
    assertThat(send("GET", "/api/admin/runs/abc", TOKEN).statusCode()).isEqualTo(400);
  }
}
