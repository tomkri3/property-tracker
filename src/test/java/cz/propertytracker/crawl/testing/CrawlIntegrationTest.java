package cz.propertytracker.crawl.testing;

import cz.propertytracker.support.PostgisTestConfiguration;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * The whole application on PostGIS (test profile, random port) plus {@link CrawlTestConfiguration}.
 * Every class with this annotation shares one Spring context.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "tracker.sources.fake.enabled=true",
      "tracker.sources.fake.base-url=http://localhost:9",
      "tracker.sources.fake.request-cap=50",
      "tracker.sources.fake.max-pages=7",
      "tracker.sources.fakefull.enabled=true",
      "tracker.sources.fakefull.base-url=http://localhost:9",
      "tracker.sources.fakefull.request-cap=50",
      "tracker.sources.fakeoff.enabled=false",
      "tracker.sources.fakeoff.base-url=http://localhost:9",
      "tracker.sources.fakeoff.request-cap=50",
      "tracker.crawl.detail-cap-per-run=10",
    })
@ActiveProfiles("test")
@Import({PostgisTestConfiguration.class, CrawlTestConfiguration.class})
public @interface CrawlIntegrationTest {}
