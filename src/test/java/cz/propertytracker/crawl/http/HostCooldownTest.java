package cz.propertytracker.crawl.http;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.testing.TestClock;
import cz.propertytracker.support.WireMockSupport;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link DefaultPoliteHttpClient} after a 403/429 (R2 item 8): the host is left alone, for every
 * session, until {@code Retry-After} or for 6 hours, without any I/O; and pacing keyed by the host
 * name (R2 item 10). WireMock on localhost.
 */
class HostCooldownTest {

  static final Instant T0 = Instant.parse("2026-12-11T10:00:00Z");

  static WireMockServer wm;
  static WireMockServer other;

  final TestClock clock = new TestClock(T0);
  final List<RequestEvent> events = Collections.synchronizedList(new ArrayList<>());
  DefaultPoliteHttpClient client;

  @BeforeAll
  static void startWireMock() {
    wm = WireMockSupport.start();
    other = WireMockSupport.start();
  }

  @AfterAll
  static void stopWireMock() {
    wm.stop();
    other.stop();
  }

  @BeforeEach
  void reset() {
    wm.resetAll();
    other.resetAll();
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubAllowAllRobots(other);
    wm.stubFor(get(urlEqualTo("/ok")).willReturn(aResponse().withStatus(200).withBody("ok")));
    other.stubFor(get(urlEqualTo("/ok")).willReturn(aResponse().withStatus(200).withBody("ok")));
  }

  @AfterEach
  void closeClient() {
    if (client != null) {
      client.close();
    }
  }

  DefaultPoliteHttpClient client(Duration minDelay, String... hosts) {
    TrackerProperties.Http s =
        PoliteHttpClientTest.settings(minDelay, Duration.ZERO, 3, List.of(hosts));
    client =
        new DefaultPoliteHttpClient(
            s,
            new HostPolicy(s.allowedHosts(), Map.of(), false, List::of),
            new RobotsGuard(s.userAgent(), Duration.ofHours(24), clock),
            clock);
    client.addListener(events::add);
    return client;
  }

  static URI uri(WireMockServer server, String path) {
    return URI.create(WireMockSupport.baseUrl(server) + path);
  }

  void stubBlocked(String path, int status, String retryAfter) {
    var response = aResponse().withStatus(status);
    if (retryAfter != null) {
      response = response.withHeader("Retry-After", retryAfter);
    }
    wm.stubFor(get(urlEqualTo(path)).willReturn(response));
  }

  @Test
  void a429BlocksTheHostForEverySessionUntilRetryAfterWithoutAnyRequest() {
    stubBlocked("/limited", 429, "120");
    client(Duration.ZERO, "localhost");
    HttpSession crawl = client.openSession("idnes", 10);

    assertThatThrownBy(() -> crawl.get(uri(wm, "/limited")))
        .isInstanceOfSatisfying(
            SourceBlockedException.class,
            e -> {
              assertThat(e.status()).isEqualTo(429);
              assertThat(e.blockedUntil()).isBetween(T0.plusSeconds(120), T0.plusSeconds(121));
            });
    assertThat(client.blockedUntil("LOCALHOST")).isPresent();

    // the same session, a watchlist session and an admin session: refused before any I/O
    for (HttpSession session :
        List.of(crawl, client.openSession("watchlist", 10), client.openSession("admin", 10))) {
      assertThatThrownBy(() -> session.get(uri(wm, "/ok")))
          .isInstanceOfSatisfying(
              SourceBlockedException.class,
              e -> {
                assertThat(e.status()).isEqualTo(429);
                assertThat(e.getMessage()).contains("no request to this host until");
              });
    }
    wm.verify(0, getRequestedFor(urlEqualTo("/ok")));
    wm.verify(1, getRequestedFor(urlEqualTo("/limited")));
    assertThat(crawl.requestsMade()).isEqualTo(1);

    clock.advance(Duration.ofSeconds(118));
    assertThatThrownBy(() -> client.openSession("idnes", 10).get(uri(wm, "/ok")))
        .isInstanceOf(SourceBlockedException.class);
    clock.advance(Duration.ofSeconds(3));
    assertThat(client.openSession("idnes", 10).get(uri(wm, "/ok")).status()).isEqualTo(200);
    assertThat(client.blockedUntil("localhost")).isEmpty();
  }

  @Test
  void withoutRetryAfterTheHostIsLeftAloneForSixHours() {
    stubBlocked("/forbidden", 403, null);
    client(Duration.ZERO, "localhost");
    assertThatThrownBy(() -> client.openSession("bazos", 10).get(uri(wm, "/forbidden")))
        .isInstanceOf(SourceBlockedException.class);
    assertThat(client.blockedUntil("localhost").orElseThrow())
        .isBetween(T0.plus(Duration.ofHours(6)), T0.plus(Duration.ofHours(6)).plusSeconds(1));

    clock.advance(Duration.ofHours(6).minusMinutes(1));
    assertThatThrownBy(() -> client.openSession("bazos", 10).get(uri(wm, "/ok")))
        .isInstanceOf(SourceBlockedException.class);
    clock.advance(Duration.ofMinutes(2));
    assertThat(client.openSession("bazos", 10).get(uri(wm, "/ok")).status()).isEqualTo(200);
  }

  @Test
  void retryAfterAsAnHttpDateIsHonoured() {
    String date =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(
            T0.plus(Duration.ofHours(2)).atZone(ZoneOffset.UTC));
    stubBlocked("/limited", 429, date);
    client(Duration.ZERO, "localhost");
    assertThatThrownBy(() -> client.openSession("remax", 10).get(uri(wm, "/limited")))
        .isInstanceOf(SourceBlockedException.class);
    assertThat(client.blockedUntil("localhost").orElseThrow())
        .isBetween(T0.plus(Duration.ofHours(2)).minusSeconds(1), T0.plus(Duration.ofHours(2)));
  }

  @Test
  void theCooldownIsClamped() {
    assertThat(DefaultPoliteHttpClient.cooldown(null, T0)).isEqualTo(Duration.ofHours(6));
    assertThat(DefaultPoliteHttpClient.cooldown("soon", T0)).isEqualTo(Duration.ofHours(6));
    assertThat(DefaultPoliteHttpClient.cooldown("0", T0)).isEqualTo(Duration.ofMinutes(1));
    assertThat(DefaultPoliteHttpClient.cooldown(" 600 ", T0)).isEqualTo(Duration.ofMinutes(10));
    assertThat(DefaultPoliteHttpClient.cooldown("99999999", T0)).isEqualTo(Duration.ofDays(7));
    // re-review (FIX-D): 13 or more digits fell back to 6 h instead of the 7-day maximum
    assertThat(DefaultPoliteHttpClient.cooldown("999999999999", T0)).isEqualTo(Duration.ofDays(7));
    assertThat(DefaultPoliteHttpClient.cooldown("9999999999999", T0)).isEqualTo(Duration.ofDays(7));
    assertThat(DefaultPoliteHttpClient.cooldown("123456789012345678901234567890", T0))
        .isEqualTo(Duration.ofDays(7));
    assertThat(DefaultPoliteHttpClient.cooldown("Wed, 21 Oct 2015 07:28:00 GMT", T0))
        .isEqualTo(Duration.ofMinutes(1));
  }

  /**
   * Re-review (FIX-D): the cooldown was checked before the pacing queue, so a session already
   * waiting for the host's slot sent one more request after another session's 429.
   */
  @Test
  void aSessionWaitingForTheSlotSendsNothingAfterAnotherSessionsBlock() throws Exception {
    wm.stubFor(
        get(urlEqualTo("/slow-limited"))
            .willReturn(aResponse().withStatus(429).withFixedDelay(800)));
    client(Duration.ZERO, "localhost");
    client.openSession("warm-up", 10).get(uri(wm, "/ok")); // robots.txt is cached from here on

    HttpSession crawl = client.openSession("idnes", 10);
    HttpSession watch = client.openSession("watchlist", 10);
    java.util.concurrent.ExecutorService pool =
        java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      java.util.concurrent.Future<?> first = pool.submit(() -> crawl.get(uri(wm, "/slow-limited")));
      Thread.sleep(200); // the crawl holds the slot; the watchlist session passes the old check
      java.util.concurrent.Future<?> second = pool.submit(() -> watch.get(uri(wm, "/ok")));

      for (java.util.concurrent.Future<?> f : List.of(first, second)) {
        assertThatThrownBy(() -> f.get(10, java.util.concurrent.TimeUnit.SECONDS))
            .hasCauseInstanceOf(SourceBlockedException.class);
      }
    } finally {
      pool.shutdownNow();
    }
    wm.verify(1, getRequestedFor(urlEqualTo("/ok"))); // the warm-up only
    wm.verify(1, getRequestedFor(urlEqualTo("/slow-limited")));
    assertThat(crawl.requestsMade()).isEqualTo(1);
    assertThat(watch.requestsMade()).as("refused in the slot: not counted").isZero();
  }

  @Test
  void otherHostsAreNotAffected() {
    stubBlocked("/limited", 429, null);
    client(Duration.ZERO, "localhost", "127.0.0.1");
    assertThatThrownBy(() -> client.openSession("idnes", 10).get(uri(wm, "/limited")))
        .isInstanceOf(SourceBlockedException.class);
    URI sameServerOtherHost = URI.create("http://127.0.0.1:" + wm.port() + "/ok");
    assertThat(client.openSession("idnes", 10).get(sameServerOtherHost).status()).isEqualTo(200);
    assertThat(client.blockedUntil("127.0.0.1")).isEmpty();
  }

  @Test
  void a429OnRobotsTxtBlocksTheHostToo() {
    wm.resetAll();
    stubBlocked("/robots.txt", 429, "3600");
    client(Duration.ZERO, "localhost");
    assertThatThrownBy(() -> client.openSession("idnes", 10).get(uri(wm, "/ok")))
        .isInstanceOf(SourceBlockedException.class);
    assertThatThrownBy(() -> client.openSession("idnes", 10).get(uri(wm, "/ok")))
        .isInstanceOf(SourceBlockedException.class);
    wm.verify(1, getRequestedFor(urlEqualTo("/robots.txt")));
    wm.verify(0, getRequestedFor(urlEqualTo("/ok")));
  }

  // --- pacing key (R2 item 10) -----------------------------------------------------------------

  @Test
  void thePaceKeyIsTheLowerCaseHostName() {
    assertThat(DefaultPoliteHttpClient.paceKey(URI.create("http://Reality.Bazos.CZ/inzerat/1/")))
        .isEqualTo("reality.bazos.cz");
    assertThat(DefaultPoliteHttpClient.paceKey(URI.create("https://reality.bazos.cz:443/x")))
        .isEqualTo(DefaultPoliteHttpClient.paceKey(URI.create("http://reality.bazos.cz:8080/y")));
  }

  @Test
  void twoOriginsOfOneHostShareTheGap() {
    Duration minDelay = Duration.ofMillis(300);
    client(minDelay, "localhost");
    // the same host name on two ports: before FIX-A two pacing keys, so no gap between them
    client.openSession("idnes", 10).get(uri(wm, "/ok"));
    client.openSession("idnes", 10).get(uri(other, "/ok"));

    List<RequestEvent> all = new ArrayList<>(events);
    all.sort(Comparator.comparingLong(RequestEvent::startNanos));
    assertThat(all).hasSize(4); // robots.txt and /ok on each port
    for (int i = 1; i < all.size(); i++) {
      long gap = (all.get(i).startNanos() - all.get(i - 1).endNanos()) / 1_000_000;
      assertThat(gap)
          .as("gap before request %d", i)
          .isGreaterThanOrEqualTo(minDelay.toMillis() - 1);
    }
  }
}
