package cz.propertytracker.crawl.http;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.source.CrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSink;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.UrlMatch;
import cz.propertytracker.support.WireMockSupport;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link DefaultPoliteHttpClient} against WireMock: pacing, jitter, retries, blocking, redirects,
 * robots, budget, gzip, User-Agent and the host policy.
 */
class PoliteHttpClientTest {

  static final String UA = "property-tracker-test/0.1";
  static final Duration MIN_DELAY = Duration.ofMillis(300);

  /** Sleep and clock slack on Windows. */
  static final long SLACK_MS = 15;

  static WireMockServer wm;

  DefaultPoliteHttpClient client;
  final List<RequestEvent> events = Collections.synchronizedList(new ArrayList<>());

  @BeforeAll
  static void startWireMock() {
    wm = WireMockSupport.start();
  }

  @AfterAll
  static void stopWireMock() {
    wm.stop();
  }

  @BeforeEach
  void reset() {
    wm.resetAll();
    events.clear();
  }

  @AfterEach
  void closeClient() {
    if (client != null) {
      client.close();
    }
  }

  static TrackerProperties.Http settings(
      Duration minDelay, Duration jitter, int maxAttempts, List<String> allowedHosts) {
    return new TrackerProperties.Http(
        UA,
        minDelay,
        jitter,
        maxAttempts,
        List.of(Duration.ofMillis(10)),
        Duration.ofSeconds(2),
        Duration.ofSeconds(2),
        5,
        Duration.ofHours(24),
        allowedHosts);
  }

  DefaultPoliteHttpClient client(TrackerProperties.Http settings, HostPolicy policy) {
    client =
        new DefaultPoliteHttpClient(
            settings,
            policy,
            new RobotsGuard(settings.userAgent(), Duration.ofHours(24), Clock.systemUTC()));
    client.addListener(events::add);
    return client;
  }

  DefaultPoliteHttpClient localClient(Duration minDelay, Duration jitter) {
    TrackerProperties.Http s = settings(minDelay, jitter, 3, List.of("localhost"));
    return client(s, new HostPolicy(s.allowedHosts(), Map.of(), false, List::of));
  }

  static URI uri(String path) {
    return URI.create(WireMockSupport.baseUrl(wm) + path);
  }

  List<RequestEvent> pageEvents() {
    synchronized (events) {
      return events.stream().filter(e -> !e.robots()).toList();
    }
  }

  static long gapMs(RequestEvent previous, RequestEvent next) {
    return (next.startNanos() - previous.endNanos()) / 1_000_000;
  }

  // --- pacing --------------------------------------------------------------------------------

  @Test
  void twoThreadsOnOneHostAreSerialisedWithTheMinimumGap() throws Exception {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(
        get(urlPathMatching("/page/.*"))
            .willReturn(aResponse().withStatus(200).withBody("ok").withFixedDelay(50)));
    localClient(MIN_DELAY, Duration.ZERO);

    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<?>> futures = new ArrayList<>();
      for (int t = 0; t < 2; t++) {
        int thread = t;
        futures.add(
            pool.submit(() -> {
              HttpSession session = client.openSession("test", 10);
              start.await();
              for (int i = 0; i < 3; i++) {
                assertThat(session.get(uri("/page/" + thread + "-" + i)).status()).isEqualTo(200);
              }
              return null;
            }));
      }
      start.countDown();
      for (Future<?> f : futures) {
        f.get();
      }
    }

    List<RequestEvent> all = new ArrayList<>(events);
    all.sort(Comparator.comparingLong(RequestEvent::startNanos));
    assertThat(all).hasSize(7); // robots.txt once + 6 pages
    assertThat(all.getFirst().robots()).isTrue();
    for (int i = 1; i < all.size(); i++) {
      assertThat(all.get(i).startNanos())
          .as("request %d starts after the previous one ended", i)
          .isGreaterThan(all.get(i - 1).endNanos());
      assertThat(gapMs(all.get(i - 1), all.get(i)))
          .as("gap before request %d", i)
          .isGreaterThanOrEqualTo(MIN_DELAY.toMillis() - 1);
    }
  }

  @Test
  void jitterStaysWithinItsBounds() {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(get(urlPathMatching("/j/.*")).willReturn(aResponse().withStatus(200)));
    Duration jitter = Duration.ofMillis(200);
    localClient(MIN_DELAY, jitter);
    HttpSession session = client.openSession("test", 20);
    for (int i = 0; i < 6; i++) {
      session.get(uri("/j/" + i));
    }
    List<RequestEvent> all = new ArrayList<>(events);
    for (int i = 1; i < all.size(); i++) {
      long gap = gapMs(all.get(i - 1), all.get(i));
      assertThat(gap)
          .isBetween(MIN_DELAY.toMillis() - 1, MIN_DELAY.plus(jitter).toMillis() + 100 + SLACK_MS);
    }
  }

  @Test
  void jitterIsUniformWithinZeroAndTheBound() {
    HostPacer pacer =
        new HostPacer(
            Duration.ofMillis(2000),
            Duration.ofMillis(1000),
            origin -> Optional.empty(),
            java.util.random.RandomGenerator.of("L64X128MixRandom"));
    long min = Long.MAX_VALUE;
    long max = Long.MIN_VALUE;
    for (int i = 0; i < 5000; i++) {
      long gap = pacer.gapNanos("http://x:80");
      min = Math.min(min, gap);
      max = Math.max(max, gap);
    }
    assertThat(min).isGreaterThanOrEqualTo(2_000_000_000L).isLessThan(2_050_000_000L);
    assertThat(max).isLessThanOrEqualTo(3_000_000_000L).isGreaterThan(2_950_000_000L);
  }

  @Test
  void largerCrawlDelayReplacesTheMinimumDelay() {
    WireMockSupport.stubRobots(wm, "User-agent: *\nCrawl-delay: 1\nDisallow:\n");
    wm.stubFor(get(urlPathMatching("/cd/.*")).willReturn(aResponse().withStatus(200)));
    localClient(MIN_DELAY, Duration.ZERO);
    HttpSession session = client.openSession("test", 10);
    session.get(uri("/cd/1"));
    session.get(uri("/cd/2"));
    List<RequestEvent> pages = pageEvents();
    assertThat(gapMs(pages.get(0), pages.get(1))).isGreaterThanOrEqualTo(999);
  }

  // --- retries and status handling -----------------------------------------------------------

  @Test
  void a503IsRetriedAndCounted() {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(
        get(urlEqualTo("/flaky"))
            .inScenario("503")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withStatus(503))
            .willSetStateTo("ok"));
    wm.stubFor(
        get(urlEqualTo("/flaky"))
            .inScenario("503")
            .whenScenarioStateIs("ok")
            .willReturn(aResponse().withStatus(200).withBody("fine")));
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 10);

    HttpResponse r = session.get(uri("/flaky"));

    assertThat(r.status()).isEqualTo(200);
    assertThat(r.text()).isEqualTo("fine");
    assertThat(session.requestsMade()).isEqualTo(2);
    assertThat(pageEvents()).extracting(RequestEvent::attempt).containsExactly(1, 2);
  }

  @Test
  void anIoFaultIsRetried() {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(
        get(urlEqualTo("/reset"))
            .inScenario("io")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))
            .willSetStateTo("ok"));
    wm.stubFor(
        get(urlEqualTo("/reset"))
            .inScenario("io")
            .whenScenarioStateIs("ok")
            .willReturn(aResponse().withStatus(200)));
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 10);

    assertThat(session.get(uri("/reset")).status()).isEqualTo(200);
    assertThat(session.requestsMade()).isEqualTo(2);
    assertThat(pageEvents().getFirst().error()).isNotNull();
  }

  @Test
  void aReadTimeoutIsRetried() {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(
        get(urlEqualTo("/slow"))
            .inScenario("timeout")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withStatus(200).withFixedDelay(1500))
            .willSetStateTo("ok"));
    wm.stubFor(
        get(urlEqualTo("/slow"))
            .inScenario("timeout")
            .whenScenarioStateIs("ok")
            .willReturn(aResponse().withStatus(200).withBody("quick")));
    TrackerProperties.Http base = settings(Duration.ZERO, Duration.ZERO, 3, List.of("localhost"));
    TrackerProperties.Http s =
        new TrackerProperties.Http(
            base.userAgent(),
            base.minDelay(),
            base.jitter(),
            base.maxAttempts(),
            base.retryBackoff(),
            base.connectTimeout(),
            Duration.ofMillis(500),
            base.maxRedirects(),
            base.robotsCacheTtl(),
            base.allowedHosts());
    client(s, new HostPolicy(s.allowedHosts(), Map.of(), false, List::of));
    HttpSession session = client.openSession("test", 10);

    assertThat(session.get(uri("/slow")).text()).isEqualTo("quick");
    assertThat(session.requestsMade()).isEqualTo(2);
  }

  @Test
  void retriesStopAfterMaxAttemptsInTotal() {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubStatus(wm, "/down", 503);
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 10);

    assertThatThrownBy(() -> session.get(uri("/down")))
        .isInstanceOfSatisfying(
            FetchFailedException.class, e -> assertThat(e.lastStatus()).isEqualTo(503));
    assertThat(session.requestsMade()).isEqualTo(3);
    wm.verify(3, getRequestedFor(urlEqualTo("/down")));
  }

  @Test
  void backoffWaitsBetweenTries() {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubStatus(wm, "/down", 500);
    TrackerProperties.Http base = settings(Duration.ZERO, Duration.ZERO, 3, List.of("localhost"));
    TrackerProperties.Http s =
        new TrackerProperties.Http(
            base.userAgent(),
            base.minDelay(),
            base.jitter(),
            3,
            List.of(Duration.ofMillis(200), Duration.ofMillis(400)),
            base.connectTimeout(),
            base.readTimeout(),
            base.maxRedirects(),
            base.robotsCacheTtl(),
            base.allowedHosts());
    client(s, new HostPolicy(s.allowedHosts(), Map.of(), false, List::of));
    HttpSession session = client.openSession("test", 10);

    assertThatThrownBy(() -> session.get(uri("/down"))).isInstanceOf(FetchFailedException.class);
    List<RequestEvent> tries = pageEvents();
    assertThat(tries).hasSize(3);
    assertThat(gapMs(tries.get(0), tries.get(1))).isGreaterThanOrEqualTo(199);
    assertThat(gapMs(tries.get(1), tries.get(2))).isGreaterThanOrEqualTo(399);
  }

  @Test
  void a429Or403ThrowsSourceBlockedAtOnce() {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubStatus(wm, "/limited", 429);
    WireMockSupport.stubStatus(wm, "/forbidden", 403);
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 10);

    assertThatThrownBy(() -> session.get(uri("/limited")))
        .isInstanceOfSatisfying(
            SourceBlockedException.class,
            e -> {
              assertThat(e.status()).isEqualTo(429);
              assertThat(e.host()).isEqualTo("localhost");
            });
    assertThat(session.requestsMade()).isEqualTo(1);

    // a fresh client (the first one now leaves localhost alone, see HostCooldownTest)
    client.close();
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession second = client.openSession("test", 10);
    assertThatThrownBy(() -> second.get(uri("/forbidden")))
        .isInstanceOfSatisfying(
            SourceBlockedException.class, e -> assertThat(e.status()).isEqualTo(403));
    assertThat(second.requestsMade()).isEqualTo(1);
  }

  @Test
  void notFoundAndGoneAreReturnedOtherClientErrorsThrow() {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubStatus(wm, "/gone", 410);
    WireMockSupport.stubStatus(wm, "/missing", 404);
    WireMockSupport.stubStatus(wm, "/teapot", 418);
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 10);

    assertThat(session.get(uri("/gone")).status()).isEqualTo(410);
    assertThat(session.get(uri("/missing")).status()).isEqualTo(404);
    assertThatThrownBy(() -> session.get(uri("/teapot")))
        .isInstanceOfSatisfying(
            FetchFailedException.class, e -> assertThat(e.lastStatus()).isEqualTo(418));
    assertThat(session.requestsMade()).isEqualTo(3);
  }

  // --- redirects -----------------------------------------------------------------------------

  @Test
  void redirectHopsArePacedRobotsCheckedAndCounted() {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubRedirect(wm, "/a", 302, "/b");
    WireMockSupport.stubRedirect(wm, "/b", 301, WireMockSupport.baseUrl(wm) + "/c");
    wm.stubFor(get(urlEqualTo("/c")).willReturn(aResponse().withStatus(200).withBody("end")));
    localClient(MIN_DELAY, Duration.ZERO);
    HttpSession session = client.openSession("test", 10);

    HttpResponse r = session.get(uri("/a"));

    assertThat(r.status()).isEqualTo(200);
    assertThat(r.text()).isEqualTo("end");
    assertThat(r.requestUri()).isEqualTo(uri("/a"));
    assertThat(r.finalUri()).isEqualTo(uri("/c"));
    assertThat(r.redirects()).containsExactly(uri("/b"), uri("/c"));
    assertThat(session.requestsMade()).isEqualTo(3);
    List<RequestEvent> hops = pageEvents();
    assertThat(hops).extracting(RequestEvent::hop).containsExactly(0, 1, 2);
    assertThat(gapMs(hops.get(0), hops.get(1))).isGreaterThanOrEqualTo(MIN_DELAY.toMillis() - 1);
    assertThat(gapMs(hops.get(1), hops.get(2))).isGreaterThanOrEqualTo(MIN_DELAY.toMillis() - 1);
  }

  @Test
  void redirectIntoADisallowedPathIsRefusedBeforeTheHop() {
    WireMockSupport.stubRobots(wm, "User-agent: *\nDisallow: /private/\n");
    WireMockSupport.stubRedirect(wm, "/open", 302, "/private/page");
    wm.stubFor(get(urlEqualTo("/private/page")).willReturn(aResponse().withStatus(200)));
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 10);

    assertThatThrownBy(() -> session.get(uri("/open")))
        .isInstanceOfSatisfying(
            RobotsDisallowedException.class,
            e -> assertThat(e.uri()).isEqualTo(uri("/private/page")));
    wm.verify(0, getRequestedFor(urlEqualTo("/private/page")));
    assertThat(session.requestsMade()).isEqualTo(1);
  }

  @Test
  void redirectToAHostOutsideThePolicyIsRefusedWithoutIo() {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubRedirect(wm, "/away", 302, "http://example.invalid/x");
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 10);

    assertThatThrownBy(() -> session.get(uri("/away")))
        .isInstanceOfSatisfying(
            HostNotAllowedException.class, e -> assertThat(e.host()).isEqualTo("example.invalid"));
    assertThat(session.requestsMade()).isEqualTo(1);
  }

  @Test
  void noRedirectsReturnsTheRedirectAndTooManyHopsFail() {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubRedirect(wm, "/r", 301, "/target");
    for (int i = 0; i < 7; i++) {
      WireMockSupport.stubRedirect(wm, "/loop" + i, 302, "/loop" + (i + 1));
    }
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 20);

    HttpResponse r = session.get(uri("/r"), FetchOptions.NO_REDIRECTS);
    assertThat(r.status()).isEqualTo(301);
    assertThat(r.header("Location")).contains("/target");
    assertThat(r.redirects()).isEmpty();

    assertThatThrownBy(() -> session.get(uri("/loop0"))).isInstanceOf(FetchFailedException.class);
    // the first request plus five followed hops
    wm.verify(6, getRequestedFor(urlPathMatching("/loop.*")));
  }

  // --- robots --------------------------------------------------------------------------------

  @Test
  void robotsIsFetchedOncePerHostAndShared() {
    WireMockSupport.stubRobots(wm, "User-agent: *\nDisallow: /no/\n");
    wm.stubFor(get(urlPathMatching("/yes/.*")).willReturn(aResponse().withStatus(200)));
    localClient(Duration.ZERO, Duration.ZERO);
    client.openSession("one", 5).get(uri("/yes/1"));
    client.openSession("two", 5).get(uri("/yes/2"));
    assertThatThrownBy(() -> client.openSession("two", 5).get(uri("/no/3")))
        .isInstanceOf(RobotsDisallowedException.class);
    wm.verify(1, getRequestedFor(urlEqualTo("/robots.txt")));
    wm.verify(0, getRequestedFor(urlEqualTo("/no/3")));
  }

  @Test
  void robotsAgentIsTheFirstUserAgentToken() {
    WireMockSupport.stubRobots(
        wm, "User-agent: property-tracker-test\nDisallow: /\n\nUser-agent: *\nDisallow:\n");
    localClient(Duration.ZERO, Duration.ZERO);
    assertThatThrownBy(() -> client.openSession("test", 5).get(uri("/anything")))
        .isInstanceOf(RobotsDisallowedException.class);
    assertThat(RobotsGuard.agentName("property-tracker/0.1 (private, non-commercial)"))
        .isEqualTo("property-tracker");
  }

  @Test
  void robots4xxAllowsAll() {
    WireMockSupport.stubStatus(wm, "/robots.txt", 404);
    wm.stubFor(get(urlEqualTo("/x")).willReturn(aResponse().withStatus(200)));
    localClient(Duration.ZERO, Duration.ZERO);
    assertThat(client.openSession("test", 5).get(uri("/x")).status()).isEqualTo(200);
  }

  @Test
  void robots5xxOrIoErrorDisallowsAll() {
    WireMockSupport.stubStatus(wm, "/robots.txt", 503);
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 5);
    assertThatThrownBy(() -> session.get(uri("/x"))).isInstanceOf(RobotsDisallowedException.class);
    assertThat(session.requestsMade()).isZero();
    wm.verify(0, getRequestedFor(urlEqualTo("/x")));

    client.close();
    wm.resetAll();
    wm.stubFor(
        get(urlEqualTo("/robots.txt"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    localClient(Duration.ZERO, Duration.ZERO);
    assertThatThrownBy(() -> client.openSession("test", 5).get(uri("/x")))
        .isInstanceOf(RobotsDisallowedException.class);
    wm.verify(0, getRequestedFor(urlEqualTo("/x")));
  }

  @Test
  void robots429IsABlock() {
    WireMockSupport.stubStatus(wm, "/robots.txt", 429);
    localClient(Duration.ZERO, Duration.ZERO);
    assertThatThrownBy(() -> client.openSession("test", 5).get(uri("/x")))
        .isInstanceOf(SourceBlockedException.class);
    wm.verify(0, getRequestedFor(urlEqualTo("/x")));
  }

  @Test
  void robotsFetchIsPacedLikeAnyRequest() {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(get(urlEqualTo("/x")).willReturn(aResponse().withStatus(200)));
    localClient(MIN_DELAY, Duration.ZERO);
    client.openSession("test", 5).get(uri("/x"));
    assertThat(events).hasSize(2);
    assertThat(events.get(0).robots()).isTrue();
    assertThat(gapMs(events.get(0), events.get(1)))
        .isGreaterThanOrEqualTo(MIN_DELAY.toMillis() - 1);
  }

  // --- budget, gzip, headers -----------------------------------------------------------------

  @Test
  void theRequestCapThrowsBeforeAnyIo() {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(get(urlPathMatching("/p/.*")).willReturn(aResponse().withStatus(200)));
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 2);
    session.get(uri("/p/1"));
    session.get(uri("/p/2"));

    assertThatThrownBy(() -> session.get(uri("/p/3")))
        .isInstanceOfSatisfying(
            RequestBudgetExceededException.class,
            e -> {
              assertThat(e.requestCap()).isEqualTo(2);
              assertThat(e.source()).isEqualTo("test");
            });
    wm.verify(0, getRequestedFor(urlEqualTo("/p/3")));
    assertThat(session.requestsMade()).isEqualTo(2);
  }

  @Test
  void redirectHopsCountAgainstTheCap() {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubRedirect(wm, "/a", 302, "/b");
    wm.stubFor(get(urlEqualTo("/b")).willReturn(aResponse().withStatus(200)));
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 1);
    assertThatThrownBy(() -> session.get(uri("/a")))
        .isInstanceOf(RequestBudgetExceededException.class);
    wm.verify(0, getRequestedFor(urlEqualTo("/b")));
  }

  @Test
  void gzipIsDecodedAndTheHeadersAreSent() throws IOException {
    WireMockSupport.stubAllowAllRobots(wm);
    String text = "Prodej bytu 2+kk, 54 m² – Ostrava ".repeat(50);
    wm.stubFor(
        get(urlEqualTo("/gz"))
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "text/html; charset=utf-8")
                    .withHeader("Content-Encoding", "gzip")
                    .withBody(gzip(text))));
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 5);

    HttpResponse r =
        session.get(uri("/gz"), FetchOptions.DEFAULT.withHeader("Accept", "text/html"));

    assertThat(r.text()).isEqualTo(text);
    wm.verify(
        getRequestedFor(urlEqualTo("/gz"))
            .withHeader("User-Agent", equalTo(UA))
            .withHeader("Accept-Encoding", equalTo("gzip"))
            .withHeader("Accept", equalTo("text/html"))
            .withoutHeader("Cookie"));
    wm.verify(getRequestedFor(urlEqualTo("/robots.txt")).withHeader("User-Agent", equalTo(UA)));
  }

  @Test
  void cookiesAreNeitherKeptNorSent() {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(
        get(urlEqualTo("/set"))
            .willReturn(aResponse().withStatus(200).withHeader("Set-Cookie", "sid=abc; Path=/")));
    wm.stubFor(get(urlEqualTo("/next")).willReturn(aResponse().withStatus(200)));
    localClient(Duration.ZERO, Duration.ZERO);
    HttpSession session = client.openSession("test", 5);
    session.get(uri("/set"));
    session.get(uri("/next"), FetchOptions.DEFAULT.withHeader("Cookie", "x=y"));
    wm.verify(getRequestedFor(urlEqualTo("/next")).withoutHeader("Cookie"));
  }

  // --- host policy ---------------------------------------------------------------------------

  @Test
  void aDisallowedHostGetsZeroRequestsNotEvenRobots() {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(get(urlEqualTo("/x")).willReturn(aResponse().withStatus(200)));
    TrackerProperties.Http s = settings(Duration.ZERO, Duration.ZERO, 3, List.of());
    SourceAdapter idnes = adapter("idnes", Set.of("reality.idnes.cz"));
    SourceAdapter sreality = adapter("sreality", Set.of("www.sreality.cz", "localhost"));
    HostPolicy policy =
        new HostPolicy(
            s.allowedHosts(),
            Map.of("idnes", true, "sreality", false),
            false,
            () -> List.of(idnes, sreality));
    client(s, policy);

    // host not among the enabled adapter's hosts
    assertThatThrownBy(() -> client.openSession("idnes", 5).get(uri("/x")))
        .isInstanceOf(HostNotAllowedException.class);
    // sreality is disabled: refused even though its adapter lists the host
    assertThatThrownBy(() -> client.openSession("sreality", 5).get(uri("/x")))
        .isInstanceOf(HostNotAllowedException.class);
    // unknown source
    assertThatThrownBy(() -> client.openSession("nobody", 5).get(uri("/x")))
        .isInstanceOf(HostNotAllowedException.class);

    assertThat(WireMockSupport.requests(wm)).isEmpty();
    assertThat(client.requestsSent()).isZero();
  }

  @Test
  void srealityGetsZeroRequestsEvenWhereLocalhostIsAllowed() {
    WireMockSupport.stubAllowAllRobots(wm);
    localClient(Duration.ZERO, Duration.ZERO);
    assertThatThrownBy(() -> client.openSession("sreality", 5).get(uri("/x")))
        .isInstanceOf(HostNotAllowedException.class);
    assertThatThrownBy(
            () -> client.openSession("test", 5).get(URI.create("https://www.sreality.cz/api/x")))
        .isInstanceOf(HostNotAllowedException.class);
    assertThat(WireMockSupport.requests(wm)).isEmpty();
  }

  @Test
  void srealityOptInSkipsRobotsForItsHostsOnly() {
    TrackerProperties.Http s = settings(Duration.ZERO, Duration.ZERO, 3, List.of());
    SourceAdapter sreality = adapter("sreality", Set.of("www.sreality.cz"));
    HostPolicy optedIn =
        new HostPolicy(List.of(), Map.of("sreality", false), true, () -> List.of(sreality));
    assertThat(optedIn.skipsRobots("www.sreality.cz")).isTrue();
    assertThat(optedIn.skipsRobots("localhost")).isFalse();
    optedIn.check("sreality", URI.create("https://www.sreality.cz/api/v1/estates/1"));

    HostPolicy notOptedIn =
        new HostPolicy(List.of(), Map.of("sreality", true), false, () -> List.of(sreality));
    assertThat(notOptedIn.skipsRobots("www.sreality.cz")).isFalse();
    assertThatThrownBy(
            () -> notOptedIn.check("sreality", URI.create("https://www.sreality.cz/api/x")))
        .isInstanceOf(HostNotAllowedException.class);
    assertThat(s.allowedHosts()).isEmpty();
  }

  @Test
  void enabledSourceMayFetchItsOwnHosts() {
    SourceAdapter idnes = adapter("idnes", Set.of("reality.idnes.cz"));
    HostPolicy policy =
        new HostPolicy(List.of(), Map.of("idnes", true), false, () -> List.of(idnes));
    policy.check("idnes", URI.create("https://reality.idnes.cz/s/prodej/byty/"));
    assertThatThrownBy(() -> policy.check("idnes", URI.create("https://www.bezrealitky.cz/")))
        .isInstanceOf(HostNotAllowedException.class);
    assertThatThrownBy(() -> policy.check("idnes", URI.create("ftp://reality.idnes.cz/")))
        .isInstanceOf(HostNotAllowedException.class);

    HostPolicy disabled =
        new HostPolicy(List.of(), Map.of("idnes", false), false, () -> List.of(idnes));
    assertThatThrownBy(() -> disabled.check("idnes", URI.create("https://reality.idnes.cz/")))
        .isInstanceOf(HostNotAllowedException.class);
  }

  // -------------------------------------------------------------------------------------------

  static byte[] gzip(String text) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
      gz.write(text.getBytes(StandardCharsets.UTF_8));
    }
    return out.toByteArray();
  }

  static SourceAdapter adapter(String code, Set<String> hosts) {
    return new SourceAdapter() {
      @Override
      public String code() {
        return code;
      }

      @Override
      public Set<String> hosts() {
        return hosts;
      }

      @Override
      public List<Partition> partitions() {
        return List.of();
      }

      @Override
      public Set<CrawlMode> modes() {
        return Set.of(CrawlMode.FULL);
      }

      @Override
      public CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink) {
        throw new UnsupportedOperationException();
      }

      @Override
      public DetailResult fetchDetail(ListingRef ref, CrawlContext ctx) {
        throw new UnsupportedOperationException();
      }

      @Override
      public Optional<UrlMatch> recognize(URI url) {
        return Optional.empty();
      }
    };
  }
}
