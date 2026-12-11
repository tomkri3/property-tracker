package cz.propertytracker.crawl.testing;

import cz.propertytracker.source.CrawlMode;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Beans of {@link CrawlIntegrationTest}: a ticking {@link TestClock} and three fake adapters:
 * {@code fake} (enabled, all modes), {@code fakefull} (enabled, FULL only) and {@code fakeoff}
 * (disabled).
 */
@TestConfiguration(proxyBeanMethods = false)
public class CrawlTestConfiguration {

  @Bean
  @Primary
  TestClock testClock() {
    return new TestClock(Instant.parse("2026-12-10T08:00:00Z"));
  }

  @Bean
  FakeAdapter fakeAdapter() {
    return new FakeAdapter("fake", EnumSet.allOf(CrawlMode.class));
  }

  @Bean
  FakeAdapter fakeFullOnlyAdapter() {
    return new FakeAdapter("fakefull", Set.of(CrawlMode.FULL));
  }

  @Bean
  FakeAdapter fakeDisabledAdapter() {
    return new FakeAdapter("fakeoff", Set.of(CrawlMode.FULL));
  }
}
