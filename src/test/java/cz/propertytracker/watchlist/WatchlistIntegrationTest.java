package cz.propertytracker.watchlist;

import cz.propertytracker.crawl.testing.CrawlTestConfiguration;
import cz.propertytracker.support.PostgisTestConfiguration;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

/**
 * The whole application on PostGIS (test profile, random port) with 0B's fake sources ({@code fake}
 * enabled, {@code fakeoff} disabled) and {@link WatchlistTestConfiguration}: every source's base
 * URL points at the shared {@link WatchlistWireMock} server, and a stand-in sreality adapter is
 * registered if the real one is not on the classpath. Every class with this annotation shares one
 * Spring context. Tests set {@code interest_profile} themselves (other contexts seed it too).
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
    })
@ActiveProfiles("test")
@ContextConfiguration(initializers = WatchlistWireMockInitializer.class)
@Import({
  PostgisTestConfiguration.class,
  CrawlTestConfiguration.class,
  WatchlistTestConfiguration.class
})
public @interface WatchlistIntegrationTest {}
