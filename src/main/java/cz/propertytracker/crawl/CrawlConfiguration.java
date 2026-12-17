package cz.propertytracker.crawl;

import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Shared beans of the crawl framework. */
@Configuration(proxyBeanMethods = false)
public class CrawlConfiguration {

  /** The time source of the lifecycle, the runner and the robots cache (UTC). */
  @Bean
  @ConditionalOnMissingBean
  Clock clock() {
    return Clock.systemUTC();
  }
}
