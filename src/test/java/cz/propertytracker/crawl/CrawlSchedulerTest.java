package cz.propertytracker.crawl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.testing.FakeAdapter;
import cz.propertytracker.source.CrawlMode;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.SimpleTriggerContext;

/** {@link CrawlScheduler}: what is scheduled, in which zone, and the startup run. */
class CrawlSchedulerTest {

  /** The daily defaults: every source FULL at 04:30, RE/MAX RECONCILE at 05:45. */
  static final String CRAWL = "0 30 4 * * *";

  static final String RECONCILE = "0 45 5 * * *";
  static final String WATCHLIST = "0 30 6 * * *";
  static final ZoneId PRAGUE = ZoneId.of("Europe/Prague");

  final List<Trigger> triggers = new ArrayList<>();
  final List<Runnable> tasks = new ArrayList<>();
  final TaskScheduler scheduler = mock(TaskScheduler.class);
  final CrawlRunner runner = mock(CrawlRunner.class);

  CrawlSchedulerTest() {
    when(scheduler.schedule(any(Runnable.class), any(Trigger.class)))
        .thenAnswer(inv -> {
          tasks.add(inv.getArgument(0));
          triggers.add(inv.getArgument(1));
          return mock(ScheduledFuture.class);
        });
  }

  static TrackerProperties.Source source(boolean enabled, TrackerProperties.Schedule... entries) {
    return new TrackerProperties.Source(
        enabled, URI.create("https://example.test"), 10, null, null, List.of(entries));
  }

  static TrackerProperties properties(boolean scheduleEnabled, boolean onStartup) {
    TrackerProperties.Crawl crawl =
        new TrackerProperties.Crawl(onStartup, scheduleEnabled, PRAGUE, CRAWL, RECONCILE, 300, 2.0);
    return new TrackerProperties(
        new TrackerProperties.Api("t"),
        "salt",
        null,
        crawl,
        Map.of(
            "idnes", source(true, new TrackerProperties.Schedule(CRAWL, CrawlMode.FULL)),
            "remax",
                source(
                    true,
                    new TrackerProperties.Schedule(CRAWL, CrawlMode.FULL),
                    new TrackerProperties.Schedule(RECONCILE, CrawlMode.RECONCILE)),
            "sreality", source(false, new TrackerProperties.Schedule(CRAWL, CrawlMode.FULL))),
        new TrackerProperties.Watchlist(false, WATCHLIST, 30, 200),
        null);
  }

  CrawlScheduler scheduler(TrackerProperties properties) {
    SourceRegistry registry =
        new SourceRegistry(
            List.of(
                new FakeAdapter("idnes", EnumSet.of(CrawlMode.FULL)),
                new FakeAdapter("remax", EnumSet.of(CrawlMode.FULL, CrawlMode.RECONCILE)),
                new FakeAdapter("sreality", EnumSet.of(CrawlMode.FULL))),
            properties);
    return new CrawlScheduler(properties, registry, runner, scheduler);
  }

  @Test
  void enabledSourcesGetTheirEntriesInTheConfiguredZone() {
    CrawlScheduler s = scheduler(properties(true, false));
    s.onReady();

    assertThat(s.registrations())
        .containsExactly(
            new CrawlScheduler.Registration("idnes", CrawlMode.FULL, CRAWL, PRAGUE),
            new CrawlScheduler.Registration("remax", CrawlMode.FULL, CRAWL, PRAGUE),
            new CrawlScheduler.Registration("remax", CrawlMode.RECONCILE, RECONCILE, PRAGUE));
    assertThat(triggers).hasSize(3).allMatch(t -> t instanceof CronTrigger);

    // 05:45 Prague time is 04:45 UTC in winter. lastCompletion must be set: with a null one,
    // CronTrigger starts from the wall clock and the expected instant drifts with the date.
    Instant noon = Instant.parse("2026-12-10T12:00:00Z");
    Instant next = triggers.get(2).nextExecution(new SimpleTriggerContext(noon, noon, noon));
    assertThat(next).isEqualTo(ZonedDateTime.of(2026, 12, 11, 5, 45, 0, 0, PRAGUE).toInstant());

    tasks.get(0).run();
    verify(runner).start("idnes", CrawlMode.FULL, null);
    verify(runner, never()).start(eq("sreality"), any(), any());
  }

  @Test
  void theGlobalSwitchSchedulesNothing() {
    scheduler(properties(false, false)).onReady();
    assertThat(triggers).isEmpty();
    verify(runner, never()).start(anyString(), any(), any());
  }

  @Test
  void onStartupRunsEveryEnabledSourceOnceInItsFirstMode() {
    scheduler(properties(false, true)).onReady();
    verify(runner).start("remax", CrawlMode.FULL, null);
    verify(runner).start("idnes", CrawlMode.FULL, null);
    verify(runner, times(2)).start(anyString(), any(), isNull());
  }

  /** The retries scheduled for a fixed instant (TaskScheduler.schedule(Runnable, Instant)). */
  final List<Runnable> retries = new ArrayList<>();

  final List<Instant> retryAt = new ArrayList<>();

  void captureRetries() {
    when(scheduler.schedule(any(Runnable.class), any(Instant.class)))
        .thenAnswer(inv -> {
          retries.add(inv.getArgument(0));
          retryAt.add(inv.getArgument(1));
          return mock(ScheduledFuture.class);
        });
  }

  @Test
  void aBusySourceIsRetriedEvery15MinutesFourTimesThenGivenUp() {
    captureRetries();
    when(runner.start("idnes", CrawlMode.FULL, null))
        .thenThrow(new CrawlRejectedException(CrawlRejectedException.Reason.BUSY, "busy"));
    CrawlScheduler s = scheduler(properties(true, false));
    s.onReady();
    s.trigger("idnes", CrawlMode.FULL);
    for (int i = 1; i <= CrawlScheduler.BUSY_RETRIES; i++) {
      assertThat(retries).hasSize(i);
      assertThat(retryAt.get(i - 1))
          .isBetween(
              Instant.now().plus(CrawlScheduler.BUSY_RETRY_DELAY).minusSeconds(5),
              Instant.now().plus(CrawlScheduler.BUSY_RETRY_DELAY).plusSeconds(5));
      retries.get(i - 1).run();
    }
    // the fifth attempt is rejected too: no sixth is scheduled
    assertThat(retries).hasSize(CrawlScheduler.BUSY_RETRIES);
    verify(runner, times(1 + CrawlScheduler.BUSY_RETRIES)).start("idnes", CrawlMode.FULL, null);
  }

  @Test
  void aRetryThatStartsTheCrawlIsTheLastOne() {
    captureRetries();
    when(runner.start("idnes", CrawlMode.FULL, null))
        .thenThrow(new CrawlRejectedException(CrawlRejectedException.Reason.BUSY, "busy"))
        .thenReturn(null);
    CrawlScheduler s = scheduler(properties(true, false));
    s.onReady();
    s.trigger("idnes", CrawlMode.FULL);
    retries.getFirst().run();
    assertThat(retries).hasSize(1);
    verify(runner, times(2)).start("idnes", CrawlMode.FULL, null);
  }

  @Test
  void otherRejectionsAndFailuresAreNotRetried() {
    captureRetries();
    when(runner.start("idnes", CrawlMode.FULL, null))
        .thenThrow(new CrawlRejectedException(CrawlRejectedException.Reason.SOURCE_DISABLED, "off"))
        .thenThrow(new IllegalStateException("boom"));
    CrawlScheduler s = scheduler(properties(true, false));
    s.onReady();
    s.trigger("idnes", CrawlMode.FULL);
    s.trigger("idnes", CrawlMode.FULL);
    assertThat(retries).isEmpty();
  }

  @Test
  void theOwnVirtualThreadSchedulerFires() {
    TrackerProperties.Crawl crawl =
        // test input only: every second, so the real scheduler is seen firing within the timeout
        new TrackerProperties.Crawl(false, true, PRAGUE, "* * * * * *", RECONCILE, 300, 2.0);
    TrackerProperties props =
        new TrackerProperties(
            new TrackerProperties.Api("t"),
            "salt",
            null,
            crawl,
            Map.of(
                "idnes",
                source(true, new TrackerProperties.Schedule("* * * * * *", CrawlMode.FULL))),
            new TrackerProperties.Watchlist(false, WATCHLIST, 30, 200),
            null);
    SourceRegistry registry =
        new SourceRegistry(List.of(new FakeAdapter("idnes", EnumSet.of(CrawlMode.FULL))), props);
    CrawlScheduler real = new CrawlScheduler(props, registry, runner);
    try {
      real.onReady();
      verify(runner, org.mockito.Mockito.timeout(3000).atLeastOnce())
          .start("idnes", CrawlMode.FULL, null);
    } finally {
      real.destroy();
    }
  }

  @Test
  void theLoggedNextFireIsTheNextLocalTime() {
    ZonedDateTime next = CrawlScheduler.nextFire(CRAWL, PRAGUE);
    assertThat(next.getZone()).isEqualTo(PRAGUE);
    assertThat(next.toLocalTime()).isEqualTo(java.time.LocalTime.of(4, 30));
    assertThat(next)
        .isAfter(ZonedDateTime.now(PRAGUE))
        .isBefore(ZonedDateTime.now(PRAGUE).plusDays(1));
  }
}
