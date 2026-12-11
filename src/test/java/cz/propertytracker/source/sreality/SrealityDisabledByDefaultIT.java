package cz.propertytracker.source.sreality;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_ID;
import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_URL;
import static cz.propertytracker.source.sreality.SrealityFixtures.FLATS_PATH;
import static cz.propertytracker.source.sreality.SrealityFixtures.HOUSES_PATH;
import static cz.propertytracker.source.sreality.SrealityFixtures.detailPath;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.CrawlRejectedException;
import cz.propertytracker.crawl.CrawlRunner;
import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.crawl.http.DefaultPoliteHttpClient;
import cz.propertytracker.crawl.http.HostNotAllowedException;
import cz.propertytracker.crawl.http.HostPolicy;
import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.support.WireMockSupport;
import java.net.URI;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * With the application's default configuration (test profile, no opt-in) sreality makes zero
 * requests: the runner refuses the source, and the production {@code PoliteHttpClient} refuses the
 * adapter before any I/O, robots.txt included, even with its base URL on WireMock (localhost, which
 * the test profile allows for every other source).
 */
@CrawlIntegrationTest
class SrealityDisabledByDefaultIT {

  static WireMockServer wm;

  @Autowired TrackerProperties properties;
  @Autowired SourceRegistry registry;
  @Autowired CrawlRunner runner;
  @Autowired DefaultPoliteHttpClient client;
  @Autowired SrealityAdapter bean;

  @BeforeAll
  static void startWireMock() {
    wm = WireMockSupport.start();
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubFixture(wm, FLATS_PATH, "sreality", "flats_msk.json");
    WireMockSupport.stubFixture(wm, HOUSES_PATH, "sreality", "houses_msk.json");
    WireMockSupport.stubFixture(wm, detailPath(DETAIL_ID), "sreality", "detail_9000000006.json");
  }

  @AfterAll
  static void stopWireMock() {
    wm.stop();
  }

  @Test
  void theDefaultConfigurationGivesSrealityZeroRequests() {
    TrackerProperties.Source settings = properties.source(SrealityAdapter.CODE);
    assertThat(settings.enabled()).isFalse();
    assertThat(properties.watchlist().srealityEnabled()).isFalse();
    assertThat(HostPolicy.srealityOptIn(properties)).isFalse();
    assertThat(client.policy().srealityOptIn()).isFalse();
    // the bean is registered all the same, so the watchlist recognises sreality URLs
    assertThat(registry.find(SrealityAdapter.CODE)).containsSame(bean);
    assertThat(registry.isEnabled(SrealityAdapter.CODE)).isFalse();
    assertThat(registry.enabled()).doesNotContain(bean);
    assertThat(bean.recognize(URI.create(DETAIL_URL))).isPresent();
    long before = client.requestsSent();

    // a crawl is refused by the runner
    assertThatThrownBy(() -> runner.start(SrealityAdapter.CODE, CrawlMode.FULL, null))
        .isInstanceOfSatisfying(
            CrawlRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(CrawlRejectedException.Reason.SOURCE_DISABLED));

    // and by the client: the adapter aimed at WireMock, through the production client
    SrealityAdapter adapter = new SrealityAdapter(URI.create(WireMockSupport.baseUrl(wm)));
    TestCrawlContext ctx =
        TestCrawlContext.of(client.openSession(SrealityAdapter.CODE, settings.requestCap()));
    for (var partition : adapter.partitions()) {
      assertThatThrownBy(() -> adapter.crawl(partition, CrawlMode.FULL, ctx, new CollectingSink()))
          .isInstanceOf(HostNotAllowedException.class);
    }
    ListingRef ref = new ListingRef(1, DETAIL_ID, DETAIL_URL, PropertyType.FLAT);
    assertThatThrownBy(() -> adapter.fetchDetail(ref, ctx))
        .isInstanceOf(HostNotAllowedException.class);
    // the bean itself (base URL http://localhost:9 in the test profile) is refused alike
    assertThatThrownBy(() -> bean.fetchDetail(ref, ctx))
        .isInstanceOf(HostNotAllowedException.class);

    wm.verify(0, anyRequestedFor(anyUrl()));
    wm.verify(0, getRequestedFor(urlEqualTo("/robots.txt")));
    assertThat(ctx.http().requestsMade()).isZero();
    assertThat(client.requestsSent()).isEqualTo(before);
  }
}
