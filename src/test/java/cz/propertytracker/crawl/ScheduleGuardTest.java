package cz.propertytracker.crawl;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.source.CrawlMode;
import java.net.URI;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** {@link ScheduleGuard}: no configured cron may fire twice within 24 hours. */
class ScheduleGuardTest {

  static TrackerProperties props(String cron, String daily, String watchlist, String sourceCron) {
    TrackerProperties.Crawl crawl =
        new TrackerProperties.Crawl(false, true, ZoneId.of("Europe/Prague"), cron, daily, 300, 2.0);
    return new TrackerProperties(
        new TrackerProperties.Api("t"),
        "salt",
        null,
        crawl,
        Map.of(
            "idnes",
            new TrackerProperties.Source(
                true,
                URI.create("https://example.test"),
                10,
                null,
                null,
                List.of(new TrackerProperties.Schedule(sourceCron, CrawlMode.FULL)))),
        new TrackerProperties.Watchlist(false, watchlist, 30, 200),
        null);
  }

  static final String OK = "0 30 4 * * *";

  @Test
  void theDailyDefaultsPass() {
    assertThatCode(() -> ScheduleGuard.check(props(OK, "0 45 5 * * *", "0 30 6 * * *", OK)))
        .doesNotThrowAnyException();
    assertThatCode(() -> ScheduleGuard.check(props(OK, "0 45 5 * * MON-FRI", "", OK)))
        .doesNotThrowAnyException();
  }

  @Test
  void aCrawlCronFiringTwiceADayIsRefused() {
    assertThatThrownBy(() -> ScheduleGuard.check(props("0 30 4,16 * * *", OK, OK, OK)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("CRAWL_CRON")
        .hasMessageContaining("more than once within 24 hours");
  }

  @Test
  void everyOtherCronIsCheckedToo() {
    assertThatThrownBy(() -> ScheduleGuard.check(props(OK, "0 0 * * * *", OK, OK)))
        .hasMessageContaining("CRAWL_DAILY_CRON");
    assertThatThrownBy(() -> ScheduleGuard.check(props(OK, OK, "0 */30 * * * *", OK)))
        .hasMessageContaining("WATCHLIST_REFRESH_CRON");
    assertThatThrownBy(() -> ScheduleGuard.check(props(OK, OK, OK, "0 0 */6 * * *")))
        .hasMessageContaining("tracker.sources.idnes.schedule[0]");
  }

  @Test
  void anInvalidCronIsRefusedWithItsName() {
    assertThatThrownBy(() -> ScheduleGuard.check(props("nonsense", OK, OK, OK)))
        .hasMessageContaining("Invalid cron")
        .hasMessageContaining("CRAWL_CRON");
  }
}
