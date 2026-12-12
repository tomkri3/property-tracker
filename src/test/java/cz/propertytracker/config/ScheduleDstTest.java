package cz.propertytracker.config;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.properties.HasName;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.SimpleTriggerContext;

/**
 * The default crons fire the expected number of times on the two daylight-saving days of 2027 in
 * Europe/Prague (R2 item 12): 28 March (02:00 → 03:00) and 31 October (03:00 → 02:00). The old
 * daily default 02:30 fired never on the first and twice on the second. Since the daily schedule
 * every default fires exactly once a day, at its local time: the crawl at 04:30, the RE/MAX
 * RECONCILE at 05:45, the watchlist refresh at 06:30 (the backup's 07:30 is checked by
 * backup/backup_test.sh).
 */
class ScheduleDstTest {

  static final LocalDate SPRING = LocalDate.of(2027, 3, 28);
  static final LocalDate AUTUMN = LocalDate.of(2027, 10, 31);

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(Config.class);

  /** The local times at which {@code cron} fires on {@code day} in {@code zone}. */
  static List<Instant> firings(String cron, ZoneId zone, LocalDate day) {
    CronTrigger trigger = new CronTrigger(cron, zone);
    Instant at = day.minusDays(1).atTime(LocalTime.of(23, 0)).atZone(zone).toInstant();
    List<Instant> out = new ArrayList<>();
    while (true) {
      Instant next = trigger.nextExecution(new SimpleTriggerContext(at, at, at));
      LocalDate date = next.atZone(zone).toLocalDate();
      if (date.isAfter(day)) {
        return out;
      }
      if (date.equals(day)) {
        out.add(next);
      }
      at = next;
    }
  }

  /** The local wall-clock times at which {@code cron} fires on {@code day}. */
  static List<LocalTime> localFirings(String cron, ZoneId zone, LocalDate day) {
    return firings(cron, zone, day).stream().map(i -> i.atZone(zone).toLocalTime()).toList();
  }

  @Test
  void everyDefaultCronFiresExactlyOnceAtItsLocalTimeOnBothDstDays() {
    runner.run(ctx -> {
      TrackerProperties p = ctx.getBean(TrackerProperties.class);
      ZoneId zone = p.crawl().zone();
      Map<String, LocalTime> expected =
          Map.of(
              p.crawl().cron(), LocalTime.of(4, 30),
              p.crawl().dailyCron(), LocalTime.of(5, 45),
              p.watchlist().refreshCron(), LocalTime.of(6, 30));
      assertThat(expected).hasSize(3);
      expected.forEach((cron, at) -> {
        for (LocalDate day : List.of(SPRING, AUTUMN, SPRING.minusDays(1), AUTUMN.plusDays(1))) {
          assertThat(localFirings(cron, zone, day)).as(cron + " on " + day).containsExactly(at);
        }
      });
    });
  }

  @Test
  void everySourceScheduleEntryIsOneOfTheDailyCrons() {
    runner.run(ctx -> {
      TrackerProperties p = ctx.getBean(TrackerProperties.class);
      ZoneId zone = p.crawl().zone();
      p.sources()
          .forEach((code, source) -> {
            assertThat(source.schedule()).as(code).isNotEmpty();
            for (TrackerProperties.Schedule entry : source.schedule()) {
              assertThat(entry.cron()).as(code).isIn(p.crawl().cron(), p.crawl().dailyCron());
              for (LocalDate day : List.of(SPRING, AUTUMN)) {
                List<LocalTime> at = localFirings(entry.cron(), zone, day);
                assertThat(at).as(code + " " + entry.mode() + " on " + day).hasSize(1);
                // never in the hour the clock change skips or repeats
                assertThat(at.getFirst().getHour()).as(code).isNotEqualTo(2);
              }
            }
          });
    });
  }

  /**
   * The user's rule: nothing every few hours, every job once a day. With the default config every
   * cron the app registers (the crawl crons of every source, the RE/MAX RECONCILE, the watchlist
   * refresh) fires exactly once on every day of 2027, both clock changes included; and the app has
   * no other timed job ({@code @Scheduled}, fixed rate or fixed delay). The backup's hourly retry
   * after a failed dump is a retry, not a schedule (backup/backup.sh).
   */
  @Test
  void noDefaultScheduledJobFiresMoreThanOnceADay() {
    runner.run(ctx -> {
      TrackerProperties p = ctx.getBean(TrackerProperties.class);
      ZoneId zone = p.crawl().zone();
      Set<String> crons = new LinkedHashSet<>();
      crons.add(p.crawl().cron());
      crons.add(p.crawl().dailyCron());
      crons.add(p.watchlist().refreshCron());
      p.sources().values().forEach(s -> s.schedule().forEach(e -> crons.add(e.cron())));
      assertThat(crons).hasSize(3);
      for (String cron : crons) {
        for (LocalDate day = LocalDate.of(2027, 1, 1);
            day.getYear() == 2027;
            day = day.plusDays(1)) {
          assertThat(firings(cron, zone, day)).as(cron + " on " + day).hasSize(1);
        }
      }
    });
  }

  @Test
  void theAppHasNoFixedRateOrFixedDelayJobs() {
    JavaClasses main =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("cz.propertytracker");
    noMethods().should().beAnnotatedWith(Scheduled.class).check(main);
    noClasses().should().beAnnotatedWith(EnableScheduling.class).check(main);
    noClasses()
        .should()
        .callMethodWhere(
            JavaCall.Predicates.target(
                HasName.Predicates.nameMatching(
                    "schedule(AtFixedRate|WithFixedDelay)|scheduleAtFixedRate|scheduleWithFixedDelay")))
        .check(main);
  }

  @Test
  void theOldDefaultWasSkippedInSpringAndRanTwiceInAutumn() {
    ZoneId prague = ZoneId.of("Europe/Prague");
    assertThat(firings("0 30 2 * * *", prague, SPRING)).isEmpty();
    assertThat(firings("0 30 2 * * *", prague, AUTUMN)).hasSize(2);
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(TrackerProperties.class)
  static class Config {}
}
