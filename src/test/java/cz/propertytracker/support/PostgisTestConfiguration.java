package cz.propertytracker.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Import into a {@code @SpringBootTest} (with {@code @ActiveProfiles("test")}) to run against the
 * shared {@link PostgisContainer}. Flyway applies the migrations on context start. The container is
 * not a bean, so closing one context never stops it for the others.
 *
 * <pre>{@code
 * @SpringBootTest
 * @ActiveProfiles("test")
 * @Import(PostgisTestConfiguration.class)
 * class MyRepositoryIT { ... }
 * }</pre>
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgisTestConfiguration {

  @Bean
  DynamicPropertyRegistrar postgisDataSourceProperties() {
    return PostgisContainer::registerDataSource;
  }
}
