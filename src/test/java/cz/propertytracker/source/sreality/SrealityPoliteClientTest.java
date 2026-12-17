package cz.propertytracker.source.sreality;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_ID;
import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_URL;
import static cz.propertytracker.source.sreality.SrealityFixtures.FLATS_PATH;
import static cz.propertytracker.source.sreality.SrealityFixtures.detailPath;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.http.DefaultPoliteHttpClient;
import cz.propertytracker.crawl.http.HostNotAllowedException;
import cz.propertytracker.crawl.http.HostPolicy;
import cz.propertytracker.crawl.http.RobotsGuard;
import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.support.WireMockSupport;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The adapter through the real {@link DefaultPoliteHttpClient} against WireMock (localhost only;
 * never a Seznam host). Disabled, sreality gets zero requests, robots.txt included; explicitly
 * enabled ({@code tracker.sources.sreality.enabled=true}, i.e. the owner's opt-in) it works.
 */
class SrealityPoliteClientTest {

  static final String UA = "property-tracker-test/0.1";
  static final String MISSING_ID = "9000000099";

  static WireMockServer wm;

  DefaultPoliteHttpClient client;
  SrealityAdapter adapter;

  @BeforeAll
  static void startWireMock() {
    wm = WireMockSupport.start();
  }

  @AfterAll
  static void stopWireMock() {
    wm.stop();
  }

  @BeforeEach
  void stubEverything() {
    wm.resetAll();
    adapter = new SrealityAdapter(URI.create(WireMockSupport.baseUrl(wm)));
    // everything a request could ask for is served, so only the policy can stop it
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubFixture(wm, FLATS_PATH, "sreality", "flats_msk.json");
    WireMockSupport.stubFixture(wm, detailPath(DETAIL_ID), "sreality", "detail_9000000006.json");
    WireMockSupport.stubFixture(wm, detailPath(MISSING_ID), "sreality", "detail_404.json");
  }

  @AfterEach
  void closeClient() {
    if (client != null) {
      client.close();
    }
  }

  /** The test profile's client settings: localhost only, no pacing. */
  static TrackerProperties.Http settings() {
    return new TrackerProperties.Http(
        UA,
        Duration.ZERO,
        Duration.ZERO,
        3,
        List.of(Duration.ofMillis(10)),
        Duration.ofSeconds(2),
        Duration.ofSeconds(5),
        5,
        Duration.ofHours(24),
        List.of("localhost"));
  }

  /**
   * A client whose policy has sreality enabled or not, as {@link HostPolicy#from} builds it from
   * {@code tracker.sources.sreality.enabled} (and the watchlist flag, false here).
   */
  DefaultPoliteHttpClient client(boolean srealityEnabled) {
    TrackerProperties.Http s = settings();
    HostPolicy policy =
        new HostPolicy(
            s.allowedHosts(),
            Map.of(SrealityAdapter.CODE, srealityEnabled),
            srealityEnabled,
            () -> List.of(adapter));
    client =
        new DefaultPoliteHttpClient(
            s, policy, new RobotsGuard(UA, Duration.ofHours(24), Clock.systemUTC()));
    return client;
  }

  static ListingRef ref(String id, String url) {
    return new ListingRef(1, id, url, PropertyType.FLAT);
  }

  @Test
  void disabledSrealityGetsZeroRequestsEvenOnLocalhost() {
    TestCrawlContext ctx = TestCrawlContext.of(client(false).openSession(SrealityAdapter.CODE, 20));

    assertThatThrownBy(
            () -> adapter.crawl(SrealityAdapter.FLATS, CrawlMode.FULL, ctx, new CollectingSink()))
        .isInstanceOf(HostNotAllowedException.class);
    assertThatThrownBy(
            () -> adapter.crawl(SrealityAdapter.HOUSES, CrawlMode.FULL, ctx, new CollectingSink()))
        .isInstanceOf(HostNotAllowedException.class);
    assertThatThrownBy(() -> adapter.fetchDetail(ref(DETAIL_ID, DETAIL_URL), ctx))
        .isInstanceOf(HostNotAllowedException.class);

    wm.verify(0, anyRequestedFor(anyUrl()));
    wm.verify(0, getRequestedFor(urlEqualTo("/robots.txt")));
    assertThat(WireMockSupport.requests(wm)).isEmpty();
    assertThat(client.requestsSent()).isZero();
    assertThat(ctx.http().requestsMade()).isZero();
  }

  @Test
  void disabledPolicyRefusesTheRealHostsWithoutIo() {
    // HostPolicy.check is pure: it throws before any connection, so the real host is safe here
    HostPolicy policy = client(false).policy();
    for (String uri :
        List.of(
            "https://www.sreality.cz/api/v1/estates/search?category_main_cb=1",
            "https://www.sreality.cz/robots.txt",
            "https://www.sreality.cz/api/v1/estates/" + DETAIL_ID)) {
      assertThatThrownBy(() -> policy.check(SrealityAdapter.CODE, URI.create(uri)))
          .isInstanceOf(HostNotAllowedException.class);
      // nor may another source's session reach a sreality host
      assertThatThrownBy(() -> policy.check("idnes", URI.create(uri)))
          .isInstanceOf(HostNotAllowedException.class);
    }
    assertThat(policy.skipsRobots(SrealityAdapter.HOST)).isFalse();
    wm.verify(0, anyRequestedFor(anyUrl()));
  }

  @Test
  void explicitlyEnabledTheAdapterWorksThroughTheRealClient() {
    TestCrawlContext ctx = TestCrawlContext.of(client(true).openSession(SrealityAdapter.CODE, 20));
    CollectingSink sink = new CollectingSink();

    CrawlResult r = adapter.crawl(SrealityAdapter.FLATS, CrawlMode.FULL, ctx, sink);
    DetailResult active = adapter.fetchDetail(ref(DETAIL_ID, DETAIL_URL), ctx);
    DetailResult missing =
        adapter.fetchDetail(
            ref(MISSING_ID, "https://www.sreality.cz/detail/prodej/byt/2+kk/x/" + MISSING_ID), ctx);

    assertThat(r.siteTotal()).isEqualTo(40);
    assertThat(r.itemsScanned()).isEqualTo(40);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(sink.summaries()).hasSize(40);
    assertThat(active).isInstanceOf(DetailResult.Active.class);
    assertThat(((DetailResult.Active) active).detail().fields().agencyName())
        .isEqualTo("Realitka Alfa s.r.o.");
    assertThat(missing).isEqualTo(new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));

    // localhost is not a sreality host, so its robots.txt is checked like any other
    List<String> urls = WireMockSupport.requests(wm).stream().map(LoggedRequest::getUrl).toList();
    assertThat(urls)
        .containsExactly("/robots.txt", FLATS_PATH, detailPath(DETAIL_ID), detailPath(MISSING_ID));
    wm.verify(4, getRequestedFor(anyUrl()).withHeader("User-Agent", equalTo(UA)));
    assertThat(ctx.http().requestsMade()).isEqualTo(3);
  }
}
