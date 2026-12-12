package cz.propertytracker.live;

import cz.propertytracker.crawl.http.HttpClientConfiguration;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;

/**
 * The live harness context: the adapters ({@code cz.propertytracker.source}), the postcode registry
 * ({@code cz.propertytracker.geo}), the privacy helpers and the real {@code PoliteHttpClient}, with
 * the production configuration ({@code application.yml} and the per-source files). No database: the
 * DataSource, JDBC and Flyway auto-configurations are excluded, and nothing that persists is
 * scanned.
 */
@SpringBootConfiguration
@EnableAutoConfiguration(
    excludeName = {
      "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.JndiDataSourceAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.XADataSourceAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.health.DataSourceHealthContributorAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.metrics.DataSourcePoolMetricsAutoConfiguration",
      "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
    })
@ConfigurationPropertiesScan("cz.propertytracker")
@ComponentScan(
    basePackages = {
      "cz.propertytracker.source",
      "cz.propertytracker.geo",
      "cz.propertytracker.privacy",
    },
    excludeFilters =
        @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = TestConfiguration.class))
@Import(HttpClientConfiguration.class)
class LiveHarnessConfiguration {}
