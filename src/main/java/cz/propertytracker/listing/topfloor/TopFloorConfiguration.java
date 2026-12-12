package cz.propertytracker.listing.topfloor;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The {@link TopFloorClassifier} the lifecycle uses (it falls back to the fields rule only when no
 * bean exists): {@link TopFloorClassifier#standard()}, fields first, then description phrases.
 */
@Configuration(proxyBeanMethods = false)
public class TopFloorConfiguration {

  @Bean
  TopFloorClassifier topFloorClassifier() {
    return TopFloorClassifier.standard();
  }
}
