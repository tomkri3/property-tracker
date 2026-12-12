package cz.propertytracker.crawl.http;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.source.SourceAdapter;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the one {@link PoliteHttpClient} of the application. */
@Configuration(proxyBeanMethods = false)
public class HttpClientConfiguration {

  @Bean
  HostPolicy hostPolicy(TrackerProperties properties, ObjectProvider<SourceAdapter> adapters) {
    return HostPolicy.from(properties, () -> adapters.orderedStream().toList());
  }

  @Bean
  RobotsGuard robotsGuard(TrackerProperties properties, ObjectProvider<Clock> clock) {
    return new RobotsGuard(
        properties.http().userAgent(),
        properties.http().robotsCacheTtl(),
        clock.getIfAvailable(Clock::systemUTC));
  }

  @Bean(destroyMethod = "close")
  DefaultPoliteHttpClient politeHttpClient(
      TrackerProperties properties,
      HostPolicy hostPolicy,
      RobotsGuard robotsGuard,
      ObjectProvider<Clock> clock) {
    return new DefaultPoliteHttpClient(
        properties.http(), hostPolicy, robotsGuard, clock.getIfAvailable(Clock::systemUTC));
  }
}
