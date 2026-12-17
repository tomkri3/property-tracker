package cz.propertytracker.crawl;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.SourceAdapter;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;

/**
 * Starts crawls on schedule once the application is ready.
 *
 * <ul>
 *   <li>{@code tracker.crawl.schedule-enabled} ({@code CRAWL_SCHEDULE_ENABLED}) switches every
 *       schedule on or off.
 *   <li>Each enabled source gets its {@code tracker.sources.<code>.schedule} entries ({@code {cron,
 *       mode}}), evaluated in {@code tracker.crawl.zone} ({@code CRAWL_ZONE}). Disabled sources get
 *       none.
 *   <li>{@code tracker.crawl.on-startup} ({@code CRAWL_ON_STARTUP}) runs every enabled source once
 *       right away, in the mode of its first schedule entry (FULL if it has none).
 *   <li>A tick that finds its source busy (BUSY) is retried every {@link #BUSY_RETRY_DELAY}, at
 *       most {@link #BUSY_RETRIES} times, then logged and given up for the day. Only BUSY is
 *       retried: a run that started (and failed) is never repeated, so each job starts at most once
 *       successfully per day.
 * </ul>
 */
@Component
public class CrawlScheduler implements DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(CrawlScheduler.class);

  /** Pause between two attempts of a crawl that found its source busy. */
  static final Duration BUSY_RETRY_DELAY = Duration.ofMinutes(15);

  /** Retries after the first BUSY rejection. */
  static final int BUSY_RETRIES = 4;

  /** One registered schedule entry. */
  public record Registration(String source, CrawlMode mode, String cron, ZoneId zone) {}

  private final TrackerProperties properties;
  private final SourceRegistry registry;
  private final CrawlRunner runner;
  private final TaskScheduler scheduler;
  private final SimpleAsyncTaskScheduler ownScheduler;
  private final List<Registration> registrations = new ArrayList<>();
  private final List<ScheduledFuture<?>> futures = new CopyOnWriteArrayList<>();

  @Autowired
  public CrawlScheduler(TrackerProperties properties, SourceRegistry registry, CrawlRunner runner) {
    this(properties, registry, runner, null);
  }

  /** For tests: with an explicit scheduler (null = an own virtual-thread scheduler). */
  CrawlScheduler(
      TrackerProperties properties,
      SourceRegistry registry,
      CrawlRunner runner,
      TaskScheduler scheduler) {
    this.properties = properties;
    this.registry = registry;
    this.runner = runner;
    if (scheduler == null) {
      SimpleAsyncTaskScheduler own = new SimpleAsyncTaskScheduler();
      own.setVirtualThreads(true);
      own.setThreadNamePrefix("crawl-cron-");
      this.ownScheduler = own;
      this.scheduler = own;
    } else {
      this.ownScheduler = null;
      this.scheduler = scheduler;
    }
  }

  /** Registers the schedules and the startup run. */
  @EventListener(ApplicationReadyEvent.class)
  public void onReady() {
    TrackerProperties.Crawl crawl = properties.crawl();
    ZoneId zone = crawl.zone() == null ? ZoneId.of("Europe/Prague") : crawl.zone();
    if (!crawl.scheduleEnabled()) {
      log.info("crawl schedule disabled (CRAWL_SCHEDULE_ENABLED=false)");
    } else {
      for (SourceAdapter adapter : registry.all()) {
        String code = adapter.code();
        if (!registry.isEnabled(code)) {
          log.info("crawl schedule: source {} is disabled, not scheduled", code);
          continue;
        }
        for (TrackerProperties.Schedule entry : registry.settings(code).schedule()) {
          if (entry.cron() == null || entry.cron().isBlank() || entry.mode() == null) {
            log.warn("crawl schedule: source {} has an incomplete entry {}", code, entry);
            continue;
          }
          if (!adapter.modes().contains(entry.mode())) {
            log.warn("crawl schedule: source {} does not support mode {}", code, entry.mode());
            continue;
          }
          Registration r = new Registration(code, entry.mode(), entry.cron(), zone);
          futures.add(
              scheduler.schedule(() -> trigger(code, r.mode()), new CronTrigger(r.cron(), zone)));
          registrations.add(r);
          log.info(
              "crawl schedule: source={} mode={} cron=\"{}\" zone={} next={}",
              code,
              r.mode(),
              r.cron(),
              zone,
              nextFire(r.cron(), zone));
        }
      }
    }
    if (crawl.onStartup()) {
      for (SourceAdapter adapter : registry.enabled()) {
        List<TrackerProperties.Schedule> schedule = registry.settings(adapter.code()).schedule();
        CrawlMode mode =
            schedule.isEmpty() || schedule.getFirst().mode() == null
                ? CrawlMode.FULL
                : schedule.getFirst().mode();
        trigger(adapter.code(), mode);
      }
    }
  }

  /** The next time {@code cron} fires in {@code zone} (for the log), or null if it never does. */
  static ZonedDateTime nextFire(String cron, ZoneId zone) {
    return CronExpression.parse(cron).next(ZonedDateTime.now(zone));
  }

  /** The schedule entries registered by {@link #onReady()}. */
  public List<Registration> registrations() {
    return List.copyOf(registrations);
  }

  void trigger(String source, CrawlMode mode) {
    trigger(source, mode, 0);
  }

  /** {@code retry} = how many BUSY retries came before this attempt. */
  private void trigger(String source, CrawlMode mode, int retry) {
    try {
      runner.start(source, mode, null);
    } catch (CrawlRejectedException e) {
      if (e.reason() != CrawlRejectedException.Reason.BUSY) {
        log.warn("crawl schedule: {} {} not started: {}", source, mode, e.getMessage());
      } else if (retry >= BUSY_RETRIES) {
        log.warn(
            "crawl schedule: {} {} still busy after {} retries, giving up for today: {}",
            source,
            mode,
            BUSY_RETRIES,
            e.getMessage());
      } else {
        log.warn(
            "crawl schedule: {} {} busy, retry {}/{} in {}: {}",
            source,
            mode,
            retry + 1,
            BUSY_RETRIES,
            BUSY_RETRY_DELAY,
            e.getMessage());
        futures.add(
            scheduler.schedule(
                () -> trigger(source, mode, retry + 1), Instant.now().plus(BUSY_RETRY_DELAY)));
      }
    } catch (RuntimeException e) {
      log.error("crawl schedule: {} {} failed to start", source, mode, e);
    }
  }

  @Override
  public void destroy() {
    futures.forEach(f -> f.cancel(false));
    if (ownScheduler != null) {
      ownScheduler.close();
    }
  }
}
