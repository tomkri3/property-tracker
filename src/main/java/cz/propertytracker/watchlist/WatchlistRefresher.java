package cz.propertytracker.watchlist;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.property.PropertyMatchingService;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.SourceAdapter;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;

/**
 * Keeps watched listings that no crawl covers current (docs/PLAN.md §7a, lifecycle rule 10).
 *
 * <ul>
 *   <li>Runs on {@code WATCHLIST_REFRESH_CRON} ({@code tracker.watchlist.refresh-cron}) in {@code
 *       CRAWL_ZONE}, and only if {@code CRAWL_SCHEDULE_ENABLED} is true (the global switch).
 *   <li>Picks the actively watched ACTIVE or MISSING listings that {@link
 *       WatchlistPolicy#refreshes} accepts: {@code partition_key} null or a source no enabled crawl
 *       covers, sreality only with {@code WATCHLIST_SREALITY_ENABLED=true}. REMOVED and
 *       SOLD_CONFIRMED listings are not fetched again.
 *   <li>Per source, one WATCHLIST {@code crawl_run} and one session ({@link WatchlistFetcher}): the
 *       least recently fetched listings first, up to the source's request cap.
 *   <li>A tick that finds the previous refresh still running is skipped.
 * </ul>
 */
@Component
public class WatchlistRefresher implements DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(WatchlistRefresher.class);

  /**
   * Outcome of one refresh.
   *
   * @param runs one per source fetched
   * @param skipped watched ACTIVE/MISSING listings left out (a crawl covers them, or their source
   *     may not be fetched)
   * @param ran false if another refresh was still running
   */
  public record Report(List<WatchlistFetcher.Report> runs, int skipped, boolean ran) {}

  private final TrackerProperties properties;
  private final SourceRegistry registry;
  private final WatchlistRepository repository;
  private final WatchlistPolicy policy;
  private final WatchlistFetcher fetcher;
  private final TaskScheduler scheduler;
  private final SimpleAsyncTaskScheduler ownScheduler;
  private final AtomicBoolean running = new AtomicBoolean();
  private volatile ScheduledFuture<?> future;
  private volatile boolean scheduled;
  private final ObjectProvider<PropertyMatchingService> propertyMatching;

  @Autowired
  public WatchlistRefresher(
      TrackerProperties properties,
      SourceRegistry registry,
      WatchlistRepository repository,
      WatchlistPolicy policy,
      WatchlistFetcher fetcher,
      ObjectProvider<PropertyMatchingService> propertyMatching) {
    this(properties, registry, repository, policy, fetcher, null, propertyMatching);
  }

  /** Without property matching (tests). */
  public WatchlistRefresher(
      TrackerProperties properties,
      SourceRegistry registry,
      WatchlistRepository repository,
      WatchlistPolicy policy,
      WatchlistFetcher fetcher) {
    this(properties, registry, repository, policy, fetcher, null, null);
  }

  /** For tests: with an explicit scheduler (null = an own virtual-thread scheduler). */
  WatchlistRefresher(
      TrackerProperties properties,
      SourceRegistry registry,
      WatchlistRepository repository,
      WatchlistPolicy policy,
      WatchlistFetcher fetcher,
      TaskScheduler scheduler) {
    this(properties, registry, repository, policy, fetcher, scheduler, null);
  }

  private WatchlistRefresher(
      TrackerProperties properties,
      SourceRegistry registry,
      WatchlistRepository repository,
      WatchlistPolicy policy,
      WatchlistFetcher fetcher,
      TaskScheduler scheduler,
      ObjectProvider<PropertyMatchingService> propertyMatching) {
    this.propertyMatching = propertyMatching;
    this.properties = properties;
    this.registry = registry;
    this.repository = repository;
    this.policy = policy;
    this.fetcher = fetcher;
    if (scheduler == null) {
      SimpleAsyncTaskScheduler own = new SimpleAsyncTaskScheduler();
      own.setVirtualThreads(true);
      own.setThreadNamePrefix("watchlist-cron-");
      this.ownScheduler = own;
      this.scheduler = own;
    } else {
      this.ownScheduler = null;
      this.scheduler = scheduler;
    }
  }

  /** Registers the refresh schedule, unless {@code CRAWL_SCHEDULE_ENABLED=false}. */
  @EventListener(ApplicationReadyEvent.class)
  public void onReady() {
    TrackerProperties.Crawl crawl = properties.crawl();
    if (crawl == null || !crawl.scheduleEnabled()) {
      log.info("watchlist refresh not scheduled (CRAWL_SCHEDULE_ENABLED=false)");
      return;
    }
    String cron = properties.watchlist() == null ? null : properties.watchlist().refreshCron();
    if (cron == null || cron.isBlank()) {
      log.warn("watchlist refresh not scheduled: WATCHLIST_REFRESH_CRON is empty");
      return;
    }
    ZoneId zone = crawl.zone() == null ? ZoneId.of("Europe/Prague") : crawl.zone();
    future = scheduler.schedule(this::tick, new CronTrigger(cron, zone));
    scheduled = true;
    log.info(
        "watchlist refresh scheduled: cron=\"{}\" zone={} next={}",
        cron,
        zone,
        CronExpression.parse(cron).next(ZonedDateTime.now(zone)));
  }

  /** True once {@link #onReady()} registered the schedule. */
  public boolean scheduled() {
    return scheduled;
  }

  void tick() {
    try {
      refresh();
    } catch (RuntimeException e) {
      log.error("watchlist refresh failed", e);
    }
  }

  /** Refreshes every due watched listing now, source by source. */
  public Report refresh() {
    if (!running.compareAndSet(false, true)) {
      log.warn("watchlist refresh skipped: the previous one is still running");
      return new Report(List.of(), 0, false);
    }
    try {
      Map<String, List<ListingRef>> due = new LinkedHashMap<>();
      int skipped = 0;
      for (WatchlistRepository.Candidate c : repository.refreshCandidates()) {
        if (policy.refreshes(c.source(), c.partitionKey())) {
          due.computeIfAbsent(c.source(), k -> new ArrayList<>()).add(c.ref());
        } else {
          skipped++;
        }
      }
      List<WatchlistFetcher.Report> reports = new ArrayList<>();
      for (Map.Entry<String, List<ListingRef>> e : due.entrySet()) {
        Optional<SourceAdapter> adapter = registry.find(e.getKey());
        if (adapter.isEmpty()) {
          skipped += e.getValue().size();
          continue;
        }
        try {
          reports.add(fetcher.fetch(adapter.get(), e.getValue()));
        } catch (RuntimeException ex) {
          log.error("watchlist refresh of source {} failed", e.getKey(), ex);
        }
      }
      matchProperties(!reports.isEmpty());
      log.info(
          "watchlist refresh done: sources={} listings={} skipped={}",
          reports.size(),
          due.values().stream().mapToInt(List::size).sum(),
          skipped);
      return new Report(List.copyOf(reports), skipped, true);
    } finally {
      running.set(false);
    }
  }

  /** P2-A: the last run to finish rebuilds the properties; never throws. */
  private void matchProperties(boolean fetched) {
    PropertyMatchingService matching =
        propertyMatching == null ? null : propertyMatching.getIfAvailable();
    if (fetched && matching != null) {
      matching.afterChange("watchlist-refresh", matching.settings().matchAfterWatchlistAdd());
    }
  }

  @Override
  public void destroy() {
    ScheduledFuture<?> f = future;
    if (f != null) {
      f.cancel(false);
    }
    if (ownScheduler != null) {
      ownScheduler.close();
    }
  }
}
