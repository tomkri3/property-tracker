package cz.propertytracker.crawl;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.http.DefaultPoliteHttpClient;
import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.HostNotAllowedException;
import cz.propertytracker.crawl.http.HttpSession;
import cz.propertytracker.crawl.http.PoliteHttpClient;
import cz.propertytracker.crawl.http.RequestBudgetExceededException;
import cz.propertytracker.crawl.http.RobotsDisallowedException;
import cz.propertytracker.crawl.http.SourceBlockedException;
import cz.propertytracker.listing.ListingLifecycleService;
import cz.propertytracker.listing.RunSink;
import cz.propertytracker.privacy.Pseudonymizer;
import cz.propertytracker.property.PropertyMatchingService;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.common.SaleOffer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Runs one source: every partition in the requested mode, then the detail queue.
 *
 * <ul>
 *   <li>{@link #start} validates (unknown / disabled source, unsupported mode), takes the
 *       per-source lock (a second run of the same source is rejected as BUSY), inserts one RUNNING
 *       {@code crawl_run} per partition and runs the work on a virtual thread. Different sources
 *       run in parallel.
 *   <li>One {@link HttpSession} per source run ({@code tracker.sources.<code>.request-cap}), shared
 *       by the partitions and the detail queue.
 *   <li>Per partition: {@code adapter.crawl} with a {@link RunSink}; the status is decided by
 *       {@link #decide} (lifecycle rule 4) and the {@link CollapseGuard}; after a COMPLETE FULL run
 *       listings are marked MISSING (rule 5), after a COMPLETE RECONCILE run {@code reserved} is
 *       reconciled (rule 9).
 *   <li>A {@link SourceBlockedException} stops the source for this run (FAILED, remaining
 *       partitions skipped as FAILED, no details); the request cap stops it as PARTIAL.
 *   <li>A database that fails {@value RunSink#MAX_CONSECUTIVE_STORE_FAILURES} times in a row (the
 *       sink while crawling, or applying details) ends the run as FAILED ({@code store-failed});
 *       the remaining partitions and the detail queue are skipped.
 *   <li>Then the detail queue (rule 6) up to {@code detailCap} as a DETAIL run.
 *   <li>Then (P2-A) the incremental property matching of the listings that are new or changed
 *       ({@link PropertyMatchingService#afterChange}; {@code tracker.property.match-after-crawl}).
 *       It reads and writes the database only, and a failure never changes the run's outcome.
 *   <li>No {@code crawl_run} row stays RUNNING once its method is left, whatever is thrown (also an
 *       {@link Error}): a {@code finally} block finishes it as FAILED.
 * </ul>
 */
@Component
public class CrawlRunner implements DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(CrawlRunner.class);

  /**
   * Most parse errors (percent of the scanned cards) a COMPLETE run may have (rule 4, FIX-D; bazos
   * already refused more than this many unreadable locations).
   */
  static final double MAX_PARSE_ERROR_PCT = 1.0;

  /**
   * A started source run.
   *
   * @param runIds the {@code crawl_run} ids of the partitions, in order
   * @param completion completes when the source run (details included) is over
   */
  public record StartedRun(
      String source,
      CrawlMode mode,
      List<Long> runIds,
      int detailCap,
      CompletableFuture<SourceRunReport> completion) {}

  /** Outcome of one partition run. */
  public record PartitionReport(
      long runId,
      String partition,
      RunStatus status,
      int seen,
      int created,
      int changed,
      int itemsScanned,
      Integer siteTotal,
      int requests,
      String incompleteReason) {}

  /** Outcome of the detail queue. */
  public record DetailReport(
      long runId, RunStatus status, int attempted, int applied, int changed, int errors) {}

  /** Outcome of a source run; {@code detail} is null when no detail run happened. */
  public record SourceRunReport(
      String source, CrawlMode mode, List<PartitionReport> partitions, DetailReport detail) {}

  /** How a partition run ended. */
  record Decision(RunStatus status, String incompleteReason, String errorMessage) {}

  private final SourceRegistry registry;
  private final PoliteHttpClient http;
  private final ListingLifecycleService lifecycle;
  private final CrawlRunRepository runs;
  private final Pseudonymizer pseudonymizer;
  private final TrackerProperties properties;
  private final CollapseGuard collapseGuard;
  private final ObjectProvider<PropertyMatchingService> propertyMatching;
  private final Set<String> busy = ConcurrentHashMap.newKeySet();
  private final ExecutorService executor =
      Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("crawl-", 1).factory());

  public CrawlRunner(
      SourceRegistry registry,
      PoliteHttpClient http,
      ListingLifecycleService lifecycle,
      CrawlRunRepository runs,
      Pseudonymizer pseudonymizer,
      TrackerProperties properties,
      CollapseGuard collapseGuard,
      ObjectProvider<PropertyMatchingService> propertyMatching) {
    this.registry = registry;
    this.http = http;
    this.lifecycle = lifecycle;
    this.runs = runs;
    this.pseudonymizer = pseudonymizer;
    this.properties = properties;
    this.collapseGuard = collapseGuard;
    this.propertyMatching = propertyMatching;
  }

  /** Runs left RUNNING by a previous process can never finish: mark them FAILED. */
  @EventListener(ApplicationReadyEvent.class)
  public void failOrphanedRuns() {
    int n = runs.failOrphans(lifecycle.now());
    if (n > 0) {
      log.warn("crawl marked {} RUNNING run(s) of a previous process as FAILED", n);
    }
  }

  /** True while a run of {@code source} is in progress. */
  public boolean isBusy(String source) {
    return busy.contains(source);
  }

  /**
   * Runs {@code work} while holding the per-source run lock of every source in {@code sources}, so
   * it never overlaps a crawl of one of them, and no crawl of them starts meanwhile (BUSY). All or
   * nothing: if one source is busy, no lock is kept and {@code work} does not run (P2-D, selective
   * re-fetch).
   *
   * @throws CrawlRejectedException BUSY if a run of one of the sources is in progress
   */
  public <T> T whileHolding(Collection<String> sources, Supplier<T> work) {
    List<String> held = new ArrayList<>();
    try {
      for (String source : new TreeSet<>(sources)) {
        if (!busy.add(source)) {
          throw new CrawlRejectedException(
              CrawlRejectedException.Reason.BUSY, "a run of " + source + " is in progress");
        }
        held.add(source);
      }
      return work.get();
    } finally {
      held.forEach(busy::remove);
    }
  }

  /**
   * Starts a run of {@code source} in {@code mode} and returns at once.
   *
   * @param detailCap most detail fetches after the crawl; null = {@code
   *     tracker.crawl.detail-cap-per-run}
   * @throws CrawlRejectedException UNKNOWN_SOURCE, SOURCE_DISABLED, UNSUPPORTED_MODE or BUSY
   * @throws IllegalArgumentException if {@code detailCap} is negative
   */
  public StartedRun start(String source, CrawlMode mode, Integer detailCap) {
    Objects.requireNonNull(mode, "mode");
    SourceAdapter adapter = registry.requireEnabled(source);
    if (!adapter.modes().contains(mode)) {
      throw new CrawlRejectedException(
          CrawlRejectedException.Reason.UNSUPPORTED_MODE,
          "source "
              + source
              + " does not support mode "
              + mode
              + " (supports "
              + adapter.modes()
              + ")");
    }
    int cap = detailCap == null ? properties.crawl().detailCapPerRun() : detailCap;
    if (cap < 0) {
      throw new IllegalArgumentException("detailCap must be >= 0");
    }
    if (!busy.add(source)) {
      throw new CrawlRejectedException(
          CrawlRejectedException.Reason.BUSY, "a run of " + source + " is in progress");
    }
    List<Long> ids = new ArrayList<>();
    try {
      List<Partition> partitions = List.copyOf(adapter.partitions());
      Instant now = lifecycle.now();
      for (Partition p : partitions) {
        ids.add(runs.create(source, p.key(), mode.name(), mode.name(), now));
      }
      CompletableFuture<SourceRunReport> completion =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  return execute(adapter, mode, partitions, ids, cap);
                } finally {
                  busy.remove(source);
                }
              },
              executor);
      log.info("crawl started source={} mode={} runs={} detailCap={}", source, mode, ids, cap);
      return new StartedRun(source, mode, List.copyOf(ids), cap, completion);
    } catch (RuntimeException e) {
      busy.remove(source);
      for (Long id : ids) {
        safeFinish(id, failed("not started: " + e));
      }
      throw e;
    }
  }

  /** Lifecycle rule 4: the status of a partition run. */
  static Decision decide(
      CrawlResult r, RuntimeException failure, double tolerancePct, int sinkErrors) {
    if (failure != null) {
      return switch (failure) {
        case SourceBlockedException e ->
            new Decision(RunStatus.FAILED, "source-blocked: HTTP " + e.status(), e.getMessage());
        case RobotsDisallowedException e ->
            new Decision(RunStatus.FAILED, "robots-disallowed: " + e.uri(), e.getMessage());
        case HostNotAllowedException e ->
            new Decision(RunStatus.FAILED, "host-not-allowed: " + e.host(), e.getMessage());
        case RequestBudgetExceededException e ->
            new Decision(RunStatus.PARTIAL, "request-cap: " + e.requestCap(), e.getMessage());
        case FetchFailedException e ->
            new Decision(RunStatus.PARTIAL, "fetch-failed: " + e.uri(), e.getMessage());
        default ->
            new Decision(
                RunStatus.FAILED,
                "error: " + failure.getClass().getSimpleName(),
                String.valueOf(failure));
      };
    }
    if (r == null) {
      return new Decision(RunStatus.FAILED, "no-result", "adapter returned no CrawlResult");
    }
    if (r.incompleteReason() != null) {
      return new Decision(RunStatus.PARTIAL, r.incompleteReason(), null);
    }
    if (!r.reachedEnd()) {
      return new Decision(RunStatus.PARTIAL, "not-reached-end", null);
    }
    if (r.siteTotal() == null) {
      return new Decision(RunStatus.PARTIAL, "no-site-total", null);
    }
    long allowed = allowedDifference(r.siteTotal(), tolerancePct);
    if (Math.abs(r.itemsScanned() - r.siteTotal()) > allowed) {
      return new Decision(
          RunStatus.PARTIAL,
          String.format(
              Locale.ROOT,
              "out-of-tolerance: scanned %d of %d (tolerance %.1f%%, allowed %d)",
              r.itemsScanned(),
              r.siteTotal(),
              tolerancePct,
              allowed),
          null);
    }
    if (tooManyParseErrors(r.parseErrors(), r.itemsScanned())) {
      // FIX-D: cards that failed to parse were not stored; a COMPLETE run would mark them MISSING
      return new Decision(
          RunStatus.PARTIAL,
          String.format(
              Locale.ROOT,
              "parse-errors: %d of %d cards (max %.1f%%)",
              r.parseErrors(),
              r.itemsScanned(),
              MAX_PARSE_ERROR_PCT),
          null);
    }
    if (sinkErrors > 0) {
      return new Decision(RunStatus.PARTIAL, "sink-errors: " + sinkErrors, null);
    }
    return new Decision(RunStatus.COMPLETE, null, null);
  }

  /**
   * Rule 4 (FIX-D): more than {@value #MAX_PARSE_ERROR_PCT}% of the scanned cards failed to parse,
   * for every source (RE/MAX counts a card whose body failed as scanned).
   */
  static boolean tooManyParseErrors(int parseErrors, int itemsScanned) {
    return parseErrors > 0 && parseErrors * 100.0 > MAX_PARSE_ERROR_PCT * itemsScanned;
  }

  /**
   * Rule 4 (INT): the items a run may differ from the site total, {@code max(ceil(siteTotal * pct /
   * 100), 1)}. At least one, so a small partition (bezrealitky houses: ~23 listings, where 2% is
   * 0.46) still tolerates one listing that moved between pages.
   */
  static long allowedDifference(int siteTotal, double tolerancePct) {
    // the epsilon keeps a product that is a whole number (100 * 2% = 2) from rounding up to 3
    return Math.max((long) Math.ceil(siteTotal * tolerancePct / 100.0 - 1e-9), 1L);
  }

  // ---------------------------------------------------------------------------------------------

  private SourceRunReport execute(
      SourceAdapter adapter,
      CrawlMode mode,
      List<Partition> partitions,
      List<Long> ids,
      int detailCap) {
    String code = adapter.code();
    List<PartitionReport> reports = new ArrayList<>();
    int next = 0;
    try {
      TrackerProperties.Source settings = registry.settings(code);
      HttpSession session = http.openSession(code, settings.requestCap());
      int maxPages = settings.maxPages() == null ? Integer.MAX_VALUE : settings.maxPages();
      double tolerance = settings.effectiveTolerancePct(properties.crawl());
      boolean activeClearsReserved = !adapter.modes().contains(CrawlMode.RECONCILE);
      Instant sourceStart = lifecycle.now();
      RunCounters skip = null;
      for (; next < partitions.size(); next++) {
        Partition p = partitions.get(next);
        long id = ids.get(next);
        if (skip != null) {
          runs.finish(id, lifecycle.now(), skip);
          reports.add(report(id, p, skip));
          continue;
        }
        PartitionOutcome outcome =
            crawlPartition(
                adapter, mode, p, id, session, maxPages, tolerance, activeClearsReserved);
        reports.add(outcome.report());
        RuntimeException failure = outcome.failure();
        if (failure instanceof SourceBlockedException) {
          skip =
              failed("skipped: source blocked earlier in this run (" + failure.getMessage() + ")");
        } else if (failure instanceof RunSink.StoreFailedException) {
          skip = failed("skipped: the database failed earlier in this run");
        } else if (failure instanceof RequestBudgetExceededException) {
          skip = partial("skipped: request cap reached earlier in this run");
        } else if (Thread.currentThread().isInterrupted()) {
          skip = partial("skipped: interrupted");
        }
      }
      DetailReport detail = null;
      if (skip == null) {
        detail = detailQueue(adapter, mode, session, sourceStart, detailCap);
      } else {
        log.warn("crawl source={} detail queue skipped: {}", code, skip.incompleteReason());
      }
      matchProperties(code);
      return new SourceRunReport(code, mode, List.copyOf(reports), detail);
    } catch (RuntimeException | Error e) {
      log.error("crawl source={} aborted by an internal error", code, e);
      for (int i = next; i < ids.size(); i++) {
        safeFinish(ids.get(i), failed("internal error: " + e));
      }
      throw e;
    }
  }

  private record PartitionOutcome(PartitionReport report, RuntimeException failure) {}

  private PartitionOutcome crawlPartition(
      SourceAdapter adapter,
      CrawlMode mode,
      Partition p,
      long id,
      HttpSession session,
      int maxPages,
      double tolerance,
      boolean activeClearsReserved) {
    String code = adapter.code();
    boolean finished = false;
    Throwable abort = null;
    try {
      Instant runStart = lifecycle.now();
      runs.markStarted(id, runStart);
      PartitionOutcome outcome =
          crawlPartition(
              adapter, mode, p, id, session, maxPages, tolerance, activeClearsReserved, runStart);
      finished = true;
      return outcome;
    } catch (RuntimeException | Error e) {
      abort = e;
      throw e;
    } finally {
      if (!finished) {
        safeFinish(id, failed("aborted: " + abort));
      }
    }
  }

  private PartitionOutcome crawlPartition(
      SourceAdapter adapter,
      CrawlMode mode,
      Partition p,
      long id,
      HttpSession session,
      int maxPages,
      double tolerance,
      boolean activeClearsReserved,
      Instant runStart) {
    String code = adapter.code();
    RunSink sink =
        lifecycle.openSink(
            new ListingLifecycleService.CrawlScope(
                code, p, mode, id, runStart, activeClearsReserved));
    RunCrawlContext ctx =
        new RunCrawlContext(
            session,
            pseudonymizer,
            runStart,
            part -> runs.previousSiteTotal(code, part.key()),
            maxPages);
    int requestsBefore = session.requestsMade();
    CrawlResult result = null;
    RuntimeException failure = null;
    MDC.put(DefaultPoliteHttpClient.MDC_RUN, String.valueOf(id));
    try {
      result = adapter.crawl(p, mode, ctx, sink);
    } catch (RuntimeException e) {
      failure = e;
    } finally {
      MDC.remove(DefaultPoliteHttpClient.MDC_RUN);
    }
    Decision d;
    if (sink.aborted() != null) {
      // FIX-A: the database failed; also when the adapter swallowed the exception, the run is over
      d =
          new Decision(
              RunStatus.FAILED, "store-failed: database unavailable", sink.aborted().getMessage());
      failure = sink.aborted();
    } else {
      d = decide(result, failure, tolerance, sink.errors());
      // FIX-B: a COMPLETE run whose listings collapsed (0 seen, a large drop) is refused
      d = collapseGuard.check(code, p, mode, id, d, sink.seen());
    }
    RunCounters counters =
        new RunCounters(
            d.status(),
            result == null ? null : result.siteTotal(),
            sink.seen(),
            sink.created(),
            sink.changed(),
            result == null ? 0 : result.itemsScanned(),
            result == null ? 0 : result.pagesFetched(),
            session.requestsMade() - requestsBefore,
            (failure == null || failure == sink.aborted() ? 0 : 1) + sink.errors(),
            result == null ? 0 : result.parseErrors(),
            d.incompleteReason(),
            d.errorMessage());
    runs.finish(id, lifecycle.now(), counters);
    log.info(
        "crawl source={} partition={} mode={} run={} status={} seen={} new={} changed={}"
            + " scanned={} siteTotal={} pages={} requests={} parseErrors={} reason=\"{}\"",
        code,
        p.key(),
        mode,
        id,
        d.status(),
        counters.seen(),
        counters.created(),
        counters.changed(),
        counters.itemsScanned(),
        counters.siteTotal(),
        counters.pages(),
        counters.requests(),
        counters.parseErrors(),
        d.incompleteReason());
    if (d.status() == RunStatus.COMPLETE) {
      try {
        if (mode == CrawlMode.FULL) {
          lifecycle.markMissing(code, p, runStart);
        } else if (mode == CrawlMode.RECONCILE) {
          lifecycle.reconcileReserved(code, p, runStart);
        }
      } catch (RuntimeException e) {
        log.error("crawl source={} partition={} post-run lifecycle step failed", code, p, e);
      }
    }
    return new PartitionOutcome(report(id, p, counters), failure);
  }

  private DetailReport detailQueue(
      SourceAdapter adapter,
      CrawlMode mode,
      HttpSession session,
      Instant sourceStart,
      int detailCap) {
    String code = adapter.code();
    List<ListingRef> queue = lifecycle.detailQueue(code, sourceStart, detailCap);
    if (queue.isEmpty()) {
      return null;
    }
    Instant start = lifecycle.now();
    long id = runs.create(code, null, "DETAIL", mode.name(), start);
    boolean finished = false;
    Throwable abort = null;
    try {
      DetailReport report = detailRun(adapter, session, queue, id, start);
      finished = true;
      return report;
    } catch (RuntimeException | Error e) {
      abort = e;
      throw e;
    } finally {
      if (!finished) {
        safeFinish(id, failed("aborted: " + abort));
      }
    }
  }

  private DetailReport detailRun(
      SourceAdapter adapter, HttpSession session, List<ListingRef> queue, long id, Instant start) {
    String code = adapter.code();
    RunCrawlContext ctx =
        new RunCrawlContext(
            session,
            pseudonymizer,
            start,
            part -> runs.previousSiteTotal(code, part.key()),
            Integer.MAX_VALUE);
    int requestsBefore = session.requestsMade();
    int attempted = 0;
    int applied = 0;
    int changed = 0;
    int errors = 0;
    int storeFailuresInARow = 0;
    RunStatus status = RunStatus.COMPLETE;
    String reason = null;
    String errorMessage = null;
    MDC.put(DefaultPoliteHttpClient.MDC_RUN, String.valueOf(id));
    try {
      for (ListingRef ref : queue) {
        if (Thread.currentThread().isInterrupted()) {
          status = RunStatus.PARTIAL;
          reason = "interrupted";
          break;
        }
        attempted++;
        DetailResult result;
        try {
          result = adapter.fetchDetail(ref, ctx);
          if (result == null) {
            result = new DetailResult.Error("adapter returned null", null);
          }
        } catch (SourceBlockedException e) {
          status = RunStatus.FAILED;
          reason = "source-blocked: HTTP " + e.status();
          errorMessage = e.getMessage();
          errors++;
          break;
        } catch (RequestBudgetExceededException e) {
          attempted--;
          status = RunStatus.PARTIAL;
          reason = "request-cap: " + e.requestCap();
          break;
        } catch (FetchFailedException e) {
          result = new DetailResult.Error(String.valueOf(e.getMessage()), e.lastStatus());
        } catch (RuntimeException e) {
          result = new DetailResult.Error(String.valueOf(e), null);
        }
        if (result instanceof DetailResult.Error && !SaleOffer.isNotASale(result)) {
          // FIX-D: a page that is no sale is an answer, recorded as NOT_SALE, not a failed fetch
          errors++;
        }
        try {
          ListingLifecycleService.DetailOutcome outcome = lifecycle.applyDetail(ref, result);
          applied++;
          storeFailuresInARow = 0;
          if (outcome.changed()) {
            changed++;
          }
        } catch (RuntimeException e) {
          errors++;
          storeFailuresInARow++;
          log.warn(
              "detail listing={} could not be applied ({} in a row): {}",
              ref.listingId(),
              storeFailuresInARow,
              e.toString());
          if (storeFailuresInARow >= RunSink.MAX_CONSECUTIVE_STORE_FAILURES) {
            status = RunStatus.FAILED;
            reason = "store-failed: database unavailable";
            errorMessage =
                "store-failed: "
                    + storeFailuresInARow
                    + " consecutive database errors, last: "
                    + e.getClass().getSimpleName();
            log.error("crawl source={} detail run={} aborted: {}", code, id, errorMessage);
            break;
          }
        }
      }
    } finally {
      MDC.remove(DefaultPoliteHttpClient.MDC_RUN);
    }
    if (status == RunStatus.COMPLETE && errors > 0) {
      status = RunStatus.PARTIAL;
      reason = "detail-errors: " + errors;
    }
    RunCounters counters =
        new RunCounters(
            status,
            null,
            applied,
            0,
            changed,
            attempted,
            0,
            session.requestsMade() - requestsBefore,
            errors,
            0,
            reason,
            errorMessage);
    runs.finish(id, lifecycle.now(), counters);
    log.info(
        "crawl source={} detail run={} status={} queued={} attempted={} changed={} errors={}"
            + " requests={} reason=\"{}\"",
        code,
        id,
        status,
        queue.size(),
        attempted,
        changed,
        errors,
        counters.requests(),
        reason);
    return new DetailReport(id, status, attempted, applied, changed, errors);
  }

  /** P2-A: matches the listings this run added or changed to properties; never throws. */
  private void matchProperties(String code) {
    PropertyMatchingService matching = propertyMatching.getIfAvailable();
    if (matching != null) {
      matching.afterChange("crawl:" + code, matching.settings().matchAfterCrawl());
    }
  }

  private static PartitionReport report(long id, Partition p, RunCounters c) {
    return new PartitionReport(
        id,
        p.key(),
        c.status(),
        c.seen(),
        c.created(),
        c.changed(),
        c.itemsScanned(),
        c.siteTotal(),
        c.requests(),
        c.incompleteReason());
  }

  private static RunCounters failed(String reason) {
    return new RunCounters(RunStatus.FAILED, null, 0, 0, 0, 0, 0, 0, 0, 0, reason, null);
  }

  private static RunCounters partial(String reason) {
    return new RunCounters(RunStatus.PARTIAL, null, 0, 0, 0, 0, 0, 0, 0, 0, reason, null);
  }

  /** Finishes a run that is still RUNNING; logs instead of throwing (the database may be gone). */
  private void safeFinish(long id, RunCounters counters) {
    try {
      runs.finishIfRunning(id, lifecycle.now(), counters);
    } catch (RuntimeException e) {
      log.error("crawl could not finish run {}", id, e);
    }
  }

  @Override
  public void destroy() throws InterruptedException {
    executor.shutdownNow();
    if (!executor.awaitTermination(20, TimeUnit.SECONDS)) {
      log.warn("crawl runs still active at shutdown");
    }
  }
}
