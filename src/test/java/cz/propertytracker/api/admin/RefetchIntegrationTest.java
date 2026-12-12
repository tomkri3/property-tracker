package cz.propertytracker.api.admin;

import cz.propertytracker.crawl.testing.CrawlTestConfiguration;
import cz.propertytracker.support.PostgisTestConfiguration;
import cz.propertytracker.watchlist.WatchlistTestConfiguration;
import cz.propertytracker.watchlist.WatchlistWireMockInitializer;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

/**
 * The context of the re-fetch tests: like {@code WatchlistIntegrationTest} (fake sources, every
 * real source's base URL on the shared WireMock server), but with real pacing ({@value
 * #MIN_DELAY_MS} ms between requests to a host, no jitter), so the tests can see the gaps.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "tracker.sources.fake.enabled=true",
      "tracker.sources.fake.base-url=http://localhost:9",
      "tracker.sources.fake.request-cap=50",
      "tracker.sources.fakefull.enabled=true",
      "tracker.sources.fakefull.base-url=http://localhost:9",
      "tracker.sources.fakefull.request-cap=50",
      "tracker.sources.fakeoff.enabled=false",
      "tracker.sources.fakeoff.base-url=http://localhost:9",
      "tracker.sources.fakeoff.request-cap=50",
      "tracker.http.min-delay=" + RefetchIntegrationTest.MIN_DELAY_MS + "ms",
      "tracker.http.jitter=0",
    })
@ActiveProfiles("test")
@ContextConfiguration(initializers = WatchlistWireMockInitializer.class)
@Import({
  PostgisTestConfiguration.class,
  CrawlTestConfiguration.class,
  WatchlistTestConfiguration.class
})
public @interface RefetchIntegrationTest {

  /** {@code tracker.http.min-delay} of this context. */
  int MIN_DELAY_MS = 300;
}
