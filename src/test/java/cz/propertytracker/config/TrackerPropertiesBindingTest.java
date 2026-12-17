package cz.propertytracker.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.interest.InterestProfile;
import cz.propertytracker.source.CrawlMode;
import java.time.Duration;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** application.yml (default profile) binds to the documented defaults; env values override. */
class TrackerPropertiesBindingTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(Config.class);

  @Test
  void defaultsMatchTheContract() {
    runner.run(ctx -> {
      TrackerProperties p = ctx.getBean(TrackerProperties.class);
      assertThat(p.http().userAgent()).isEqualTo("property-tracker/0.1 (private, non-commercial)");
      assertThat(p.http().minDelay()).isEqualTo(Duration.ofSeconds(2));
      assertThat(p.http().jitter()).isEqualTo(Duration.ofSeconds(1));
      assertThat(p.http().maxAttempts()).isEqualTo(3);
      assertThat(p.http().retryBackoff())
          .containsExactly(Duration.ofSeconds(5), Duration.ofSeconds(15), Duration.ofSeconds(45));
      assertThat(p.http().readTimeout()).isEqualTo(Duration.ofSeconds(30));
      assertThat(p.http().robotsCacheTtl()).isEqualTo(Duration.ofHours(24));
      assertThat(p.http().allowedHosts()).isEmpty();

      assertThat(p.crawl().onStartup()).isFalse();
      assertThat(p.crawl().scheduleEnabled()).isTrue();
      assertThat(p.crawl().zone()).isEqualTo(ZoneId.of("Europe/Prague"));
      assertThat(p.crawl().cron()).isEqualTo("0 30 4 * * *");
      assertThat(p.crawl().dailyCron()).isEqualTo("0 45 5 * * *");
      assertThat(p.crawl().detailCapPerRun()).isEqualTo(300);
      assertThat(p.crawl().completenessTolerancePct()).isEqualTo(2.0);

      assertThat(p.sources())
          .containsOnlyKeys("idnes", "bezrealitky", "remax", "bazos", "sreality");
      assertThat(p.source("idnes").enabled()).isTrue();
      assertThat(p.source("sreality").enabled()).isFalse();
      assertThat(p.source("idnes").requestCap()).isEqualTo(600);
      assertThat(p.source("bezrealitky").requestCap()).isEqualTo(50);
      assertThat(p.source("remax").requestCap()).isEqualTo(100);
      assertThat(p.source("bazos").requestCap()).isEqualTo(1200);
      assertThat(p.source("sreality").requestCap()).isEqualTo(20);
      assertThat(p.source("idnes").baseUrl()).hasHost("reality.idnes.cz");
      assertThat(p.source("idnes").maxPages()).isNull();
      assertThat(p.source("idnes").effectiveTolerancePct(p.crawl())).isEqualTo(2.0);
      // once a day: every source FULL at 04:30, RE/MAX RECONCILE at 05:45; no NEWEST runs
      for (String code : java.util.List.of("idnes", "bezrealitky", "bazos", "sreality")) {
        assertThat(p.source(code).schedule())
            .as(code)
            .extracting(TrackerProperties.Schedule::cron, TrackerProperties.Schedule::mode)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("0 30 4 * * *", CrawlMode.FULL));
      }
      assertThat(p.source("remax").schedule())
          .extracting(TrackerProperties.Schedule::cron, TrackerProperties.Schedule::mode)
          .containsExactly(
              org.assertj.core.groups.Tuple.tuple("0 30 4 * * *", CrawlMode.FULL),
              org.assertj.core.groups.Tuple.tuple("0 45 5 * * *", CrawlMode.RECONCILE));

      assertThat(p.watchlist().srealityEnabled()).isFalse();
      assertThat(p.watchlist().refreshCron()).isEqualTo("0 30 6 * * *");

      assertThat(p.interest().flat().maxPriceCzk()).isNull();
      assertThat(p.interest().flat().minAreaM2()).isNull();
      assertThat(p.interest().flat().dispositions()).isEmpty();
      assertThat(p.interest().flat().topFloorOnly()).isFalse();
      assertThat(p.interest().flat().includeUnknownFloor()).isTrue();
      // all-empty sections bind to null: no limit (InterestProfile.fromConfig is null-safe)
      assertThat(p.interest().house()).isNull();
      assertThat(p.interest().land()).isNull();
      assertThat(p.interest().districts()).isEmpty();
    });
  }

  @Test
  void environmentValuesOverrideAndEmptyMeansNoLimit() {
    runner
        .withPropertyValues(
            "CRAWL_SCHEDULE_ENABLED=false",
            "CRAWL_CRON=0 0 * * * *",
            "INTEREST_FLAT_MAX_PRICE_CZK=",
            "INTEREST_FLAT_MIN_AREA_M2=45.5",
            "INTEREST_FLAT_DISPOSITIONS=2+kk, 3+1",
            "INTEREST_DISTRICTS=Ostrava-město,Frýdek-Místek",
            "SOURCES_SREALITY_ENABLED=true",
            "SOURCES_IDNES_REQUEST_CAP=3500")
        .run(ctx -> {
          TrackerProperties p = ctx.getBean(TrackerProperties.class);
          assertThat(p.source("idnes").requestCap()).isEqualTo(3500);
          assertThat(p.source("bazos").requestCap()).isEqualTo(1200);
          assertThat(p.crawl().scheduleEnabled()).isFalse();
          assertThat(p.source("idnes").schedule().getFirst().cron()).isEqualTo("0 0 * * * *");
          assertThat(p.interest().flat().maxPriceCzk()).isNull();
          assertThat(p.interest().flat().minAreaM2()).isEqualByComparingTo("45.5");
          assertThat(p.interest().flat().dispositions()).containsExactly("2+kk", "3+1");
          assertThat(p.interest().districts()).containsExactly("Ostrava-město", "Frýdek-Místek");
          assertThat(p.source("sreality").enabled()).isTrue();
        });
  }

  @Test
  void landMinPriceIsNullByDefaultAndBindsFromTheEnvironment() {
    runner.run(ctx -> assertThat(ctx.getBean(TrackerProperties.class).interest().land()).isNull());
    runner
        .withPropertyValues(
            "INTEREST_LAND_MIN_PRICE_CZK=500000", "INTEREST_LAND_MAX_PRICE_CZK=900000")
        .run(ctx -> {
          TrackerProperties p = ctx.getBean(TrackerProperties.class);
          assertThat(p.interest().land().minPriceCzk()).isEqualTo(500_000L);
          assertThat(p.interest().land().maxPriceCzk()).isEqualTo(900_000L);
        });
  }

  @Test
  void landMinPriceAboveTheMaxIsRefused() {
    runner
        .withPropertyValues(
            "INTEREST_LAND_MIN_PRICE_CZK=900000", "INTEREST_LAND_MAX_PRICE_CZK=500000")
        .run(ctx -> {
          TrackerProperties p = ctx.getBean(TrackerProperties.class);
          assertThatThrownBy(() -> InterestProfile.fromConfig(p.interest()))
              .isInstanceOf(IllegalStateException.class)
              .hasMessageContaining("INTEREST_LAND_MIN_PRICE_CZK")
              .hasMessageContaining("INTEREST_LAND_MAX_PRICE_CZK");
        });
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(TrackerProperties.class)
  static class Config {}
}
