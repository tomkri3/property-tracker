package cz.propertytracker.watchlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import cz.propertytracker.config.TrackerProperties;
import java.time.ZoneId;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.support.CronTrigger;

/** The refresher is scheduled on WATCHLIST_REFRESH_CRON, and only with CRAWL_SCHEDULE_ENABLED. */
class WatchlistRefresherScheduleTest {

  static TrackerProperties properties(boolean scheduleEnabled, String cron) {
    return new TrackerProperties(
        null,
        "salt",
        null,
        new TrackerProperties.Crawl(
            false,
            scheduleEnabled,
            ZoneId.of("Europe/Prague"),
            "0 30 4 * * *",
            "0 45 5 * * *",
            300,
            2.0),
        Map.of(),
        new TrackerProperties.Watchlist(false, cron, 30, 200),
        null);
  }

  @Test
  void scheduledOnTheRefreshCronInTheCrawlZone() {
    TaskScheduler scheduler = mock(TaskScheduler.class);
    WatchlistRefresher r =
        new WatchlistRefresher(properties(true, "0 30 6 * * *"), null, null, null, null, scheduler);

    r.onReady();

    ArgumentCaptor<Trigger> trigger = ArgumentCaptor.forClass(Trigger.class);
    verify(scheduler).schedule(any(Runnable.class), trigger.capture());
    assertThat(trigger.getValue()).isInstanceOf(CronTrigger.class);
    assertThat(((CronTrigger) trigger.getValue()).getExpression()).isEqualTo("0 30 6 * * *");
    assertThat(r.scheduled()).isTrue();
  }

  @Test
  void notScheduledWhenTheGlobalScheduleIsOff() {
    TaskScheduler scheduler = mock(TaskScheduler.class);
    WatchlistRefresher r =
        new WatchlistRefresher(
            properties(false, "0 30 6 * * *"), null, null, null, null, scheduler);

    r.onReady();

    verify(scheduler, never()).schedule(any(Runnable.class), any(Trigger.class));
    assertThat(r.scheduled()).isFalse();
  }

  @Test
  void notScheduledWithoutACron() {
    TaskScheduler scheduler = mock(TaskScheduler.class);
    WatchlistRefresher r =
        new WatchlistRefresher(properties(true, " "), null, null, null, null, scheduler);

    r.onReady();

    verify(scheduler, never()).schedule(any(Runnable.class), any(Trigger.class));
  }
}
