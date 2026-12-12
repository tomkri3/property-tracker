package cz.propertytracker.crawl;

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
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.common.SaleOffer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Selective re-fetch (P2-D): fetches the details of explicitly chosen listings again and applies
 * them through the lifecycle (rule 7: redaction, features, top floor, status transitions), without
 * a crawl. Used to repair stored text, e.g. descriptions damaged by an earlier redactor.
 *
 * <ul>
 *   <li>At most {@value #MAX_IDS} listing ids per call; an unknown id is reported, not fetched.
 *   <li>A listing of a disabled source (or one without an adapter) is refused before any I/O.
 *   <li>The other sources are locked with the crawl runner's per-source lock ({@link
 *       CrawlRunner#whileHolding}) for the whole call: while a crawl of one of them runs, the call
 *       is rejected (BUSY, HTTP 409) and nothing is fetched.
 *   <li>Per source, one {@link HttpSession} of the real {@link PoliteHttpClient} ({@code
 *       tracker.sources.<code>.request-cap}): pacing, robots.txt, the host policy and the cooldown
 *       apply as for crawls. A block (403/429 or an active cooldown) stops the source, the request
 *       cap stops it; robots and host-policy refusals and failed fetches are applied as {@link
 *       DetailResult.Error} (no state change).
 *   <li>Per source, one {@code crawl_run} of kind DETAIL with {@code mode} and {@code partition}
 *       null (the crawl's own DETAIL runs always have a mode).
 *   <li>Afterwards (P2-INT), when a listing was fetched, the incremental property matching of P2-A
 *       ({@link PropertyMatchingService#afterChange}, trigger {@code refetch}), like after a crawl.
 *       It reads and writes the database only and never fails the call.
 * </ul>
 */
@Service
public class DetailRefetcher {

  /** Most listing ids per call. */
  public static final int MAX_IDS = 50;

  /** Longest {@code reason}. */
  public static final int MAX_REASON = 200;

  private static final Logger log = LoggerFactory.getLogger(DetailRefetcher.class);

  /** What happened to one listing. */
  public enum Outcome {
    /** A definite result (ACTIVE, INACTIVE, NOT_FOUND, SOLD) was applied. */
    FETCHED,
    /** The page is not a sale; recorded as NOT_SALE. */
    NOT_SALE,
    /** The fetch failed or was refused (robots, host policy); applied as Error, no state change. */
    ERROR,
    /** The host is blocked (403/429 or an active cooldown); the source stopped. */
    BLOCKED,
    /** Not attempted: the source stopped earlier (block, request cap). */
    NOT_FETCHED,
    /** The source is disabled or has no adapter: no request was made. */
    REFUSED,
    /** No listing with this id. */
    UNKNOWN_LISTING,
    /** Fetched, but the lifecycle could not store the result. */
    APPLY_FAILED
  }

  /**
   * The result for one listing id.
   *
   * @param outcome what happened
   * @param result the adapter's answer: ACTIVE, INACTIVE, NOT_FOUND, SOLD or ERROR; null if none
   * @param message the error or refusal, else null
   * @param statusBefore {@code listing.status} before
   * @param statusAfter {@code listing.status} after
   * @param lastDetailStatus {@code listing.last_detail_status} after
   * @param changed an observed listing value changed (lifecycle rule 7)
   * @param descriptionChanged the stored description text changed
   */
  public record ListingResult(
      long listingId,
      String source,
      Outcome outcome,
      String result,
      String message,
      String statusBefore,
      String statusAfter,
      String lastDetailStatus,
      Boolean changed,
      Boolean descriptionChanged) {

    static ListingResult of(long id, String source, Outcome outcome, String message) {
      return new ListingResult(id, source, outcome, null, message, null, null, null, null, null);
    }
  }

  /** The {@code crawl_run} of one source. */
  public record SourceRun(
      String source,
      long runId,
      String status,
      int attempted,
      int applied,
      int changed,
      int errors,
      int requests,
      String incompleteReason) {}

  /**
   * The whole call.
   *
   * @param requested distinct listing ids asked for
   * @param requests HTTP requests sent (robots.txt not counted)
   * @param results one per distinct id, in request order
   */
  public record Report(
      String reason,
      int requested,
      int requests,
      List<SourceRun> runs,
      List<ListingResult> results) {}

  private record Target(ListingRef ref, String source) {}

  private final SourceRegistry registry;
  private final PoliteHttpClient http;
  private final ListingLifecycleService lifecycle;
  private final CrawlRunRepository runs;
  private final CrawlRunner runner;
  private final Pseudonymizer pseudonymizer;
  private final JdbcClient jdbc;
  private final ObjectProvider<PropertyMatchingService> propertyMatching;

  public DetailRefetcher(
      SourceRegistry registry,
      PoliteHttpClient http,
      ListingLifecycleService lifecycle,
      CrawlRunRepository runs,
      CrawlRunner runner,
      Pseudonymizer pseudonymizer,
      JdbcClient jdbc,
      ObjectProvider<PropertyMatchingService> propertyMatching) {
    this.registry = registry;
    this.http = http;
    this.lifecycle = lifecycle;
    this.runs = runs;
    this.runner = runner;
    this.pseudonymizer = pseudonymizer;
    this.jdbc = jdbc;
    this.propertyMatching = propertyMatching;
  }

  /**
   * Re-fetches the details of {@code listingIds} (duplicates count once, order kept).
   *
   * @param reason why, for the log and the answer (required, at most {@value #MAX_REASON} chars)
   * @throws IllegalArgumentException no ids, more than {@value #MAX_IDS}, a null id or a bad reason
   * @throws CrawlRejectedException BUSY while a crawl of one of the sources runs (nothing fetched)
   */
  public Report refetch(List<Long> listingIds, String reason) {
    if (listingIds == null || listingIds.isEmpty()) {
      throw new IllegalArgumentException("listingIds must name at least one listing");
    }
    if (listingIds.size() > MAX_IDS) {
      throw new IllegalArgumentException(
          "at most " + MAX_IDS + " listing ids per call (got " + listingIds.size() + ")");
    }
    if (listingIds.stream().anyMatch(Objects::isNull)) {
      throw new IllegalArgumentException("listingIds must not contain null");
    }
    String why = reason == null ? "" : reason.strip();
    if (why.isEmpty() || why.length() > MAX_REASON) {
      throw new IllegalArgumentException("reason is required (1 to " + MAX_REASON + " characters)");
    }
    List<Long> ids = List.copyOf(new LinkedHashSet<>(listingIds));
    Map<Long, Target> found = load(ids);

    Map<Long, ListingResult> results = new LinkedHashMap<>();
    Map<String, List<ListingRef>> bySource = new LinkedHashMap<>();
    for (long id : ids) {
      Target t = found.get(id);
      if (t == null) {
        results.put(id, ListingResult.of(id, null, Outcome.UNKNOWN_LISTING, "no such listing"));
      } else if (registry.find(t.source()).isEmpty()) {
        results.put(
            id,
            ListingResult.of(
                id, t.source(), Outcome.REFUSED, "no adapter for source " + t.source()));
      } else if (!registry.isEnabled(t.source())) {
        results.put(
            id,
            ListingResult.of(
                id, t.source(), Outcome.REFUSED, "source " + t.source() + " is disabled"));
      } else {
        results.put(id, null); // keeps the request order
        bySource.computeIfAbsent(t.source(), s -> new ArrayList<>()).add(t.ref());
      }
    }
    log.info(
        "refetch requested ids={} sources={} reason=\"{}\"", ids, bySource.keySet(), oneLine(why));

    List<SourceRun> sourceRuns =
        runner.whileHolding(
            bySource.keySet(),
            () -> {
              List<SourceRun> done = new ArrayList<>();
              bySource.forEach((code, refs) -> {
                SourceAdapter adapter = registry.find(code).orElseThrow();
                done.add(runSource(adapter, refs, why, results));
              });
              return done;
            });
    if (sourceRuns.stream().anyMatch(r -> r.applied() > 0)) {
      matchProperties();
    }
    return new Report(
        why,
        ids.size(),
        sourceRuns.stream().mapToInt(SourceRun::requests).sum(),
        List.copyOf(sourceRuns),
        List.copyOf(results.values()));
  }

  /** P2-A: matches the listings the re-fetch changed to properties; never throws. */
  private void matchProperties() {
    PropertyMatchingService matching = propertyMatching.getIfAvailable();
    if (matching != null) {
      matching.afterChange("refetch", true);
    }
  }

  private SourceRun runSource(
      SourceAdapter adapter, List<ListingRef> refs, String why, Map<Long, ListingResult> results) {
    String code = adapter.code();
    Instant start = lifecycle.now();
    long runId = runs.create(code, null, "DETAIL", null, start);
    boolean finished = false;
    Throwable abort = null;
    SourceRun failed = null;
    try {
      SourceRun run = fetchAll(adapter, refs, runId, start, why, results);
      finished = true;
      return run;
    } catch (RuntimeException e) {
      // outside the per-listing guard: report it per id, the call still answers
      abort = e;
      log.error("refetch source={} run={} aborted", code, runId, e);
      failed = failedSource(code, runId, refs, results);
      return failed;
    } catch (Error e) {
      abort = e;
      throw e;
    } finally {
      if (!finished) {
        try {
          runs.finishIfRunning(
              runId,
              lifecycle.now(),
              new RunCounters(
                  RunStatus.FAILED,
                  null,
                  0,
                  0,
                  0,
                  0,
                  0,
                  0,
                  0,
                  0,
                  "aborted: " + abort.getClass().getSimpleName(),
                  null));
        } catch (RuntimeException e) {
          log.error("refetch could not finish run {}", runId, e);
        }
      }
    }
  }

  /** The ids of {@code refs} without a result get ERROR "failed: source" (fixed text). */
  private static SourceRun failedSource(
      String code, long runId, List<ListingRef> refs, Map<Long, ListingResult> results) {
    for (ListingRef ref : refs) {
      if (results.get(ref.listingId()) == null) {
        results.put(
            ref.listingId(),
            ListingResult.of(ref.listingId(), code, Outcome.ERROR, "failed: source"));
      }
    }
    return new SourceRun(code, runId, RunStatus.FAILED.name(), 0, 0, 0, refs.size(), 0, "aborted");
  }

  /** A fixed code for a failed fetch: never the exception text. */
  static String fetchFailure(FetchFailedException e) {
    return e.lastStatus() != null ? "HTTP " + e.lastStatus() : "failed: network";
  }

  private SourceRun fetchAll(
      SourceAdapter adapter,
      List<ListingRef> refs,
      long runId,
      Instant start,
      String why,
      Map<Long, ListingResult> results) {
    String code = adapter.code();
    HttpSession session = http.openSession(code, registry.settings(code).requestCap());
    RunCrawlContext ctx =
        new RunCrawlContext(
            session,
            pseudonymizer,
            start,
            part -> runs.previousSiteTotal(code, part.key()),
            Integer.MAX_VALUE);
    int attempted = 0;
    int applied = 0;
    int changed = 0;
    int errors = 0;
    int storeFailuresInARow = 0;
    RunStatus status = RunStatus.COMPLETE;
    String reason = null;
    String errorMessage = null;
    MDC.put(DefaultPoliteHttpClient.MDC_RUN, String.valueOf(runId));
    try {
      for (ListingRef ref : refs) {
        long id = ref.listingId();
        if (reason != null) {
          results.put(id, ListingResult.of(id, code, Outcome.NOT_FETCHED, reason));
          continue;
        }
        if (Thread.currentThread().isInterrupted()) {
          status = RunStatus.PARTIAL;
          reason = "interrupted";
          results.put(id, ListingResult.of(id, code, Outcome.NOT_FETCHED, reason));
          continue;
        }
        attempted++;
        Optional<String> descriptionBefore = description(id);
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
          results.put(id, ListingResult.of(id, code, Outcome.BLOCKED, reason));
          continue;
        } catch (RequestBudgetExceededException e) {
          attempted--;
          status = RunStatus.PARTIAL;
          reason = "request-cap: " + e.requestCap();
          results.put(id, ListingResult.of(id, code, Outcome.NOT_FETCHED, reason));
          continue;
        } catch (RobotsDisallowedException e) {
          result = new DetailResult.Error("robots-disallowed", null);
        } catch (HostNotAllowedException e) {
          result = new DetailResult.Error("host-not-allowed", null);
        } catch (FetchFailedException e) {
          result = new DetailResult.Error(fetchFailure(e), e.lastStatus());
        } catch (RuntimeException e) {
          log.warn("refetch listing={} fetch failed: {}", id, e.toString());
          result = new DetailResult.Error("failed: error", null);
        }
        boolean notSale = SaleOffer.isNotASale(result);
        String message = result instanceof DetailResult.Error e ? e.message() : null;
        if (result instanceof DetailResult.Error && !notSale) {
          errors++;
        }
        ListingLifecycleService.DetailOutcome outcome;
        try {
          outcome = lifecycle.applyDetail(ref, result);
          applied++;
          storeFailuresInARow = 0;
          if (outcome.changed()) {
            changed++;
          }
        } catch (RuntimeException e) {
          errors++;
          storeFailuresInARow++;
          log.warn("refetch listing={} could not be applied: {}", id, e.toString());
          results.put(
              id,
              new ListingResult(
                  id,
                  code,
                  Outcome.APPLY_FAILED,
                  kind(result),
                  "APPLY_FAILED: db",
                  null,
                  null,
                  null,
                  null,
                  null));
          if (storeFailuresInARow >= RunSink.MAX_CONSECUTIVE_STORE_FAILURES) {
            status = RunStatus.FAILED;
            reason = "store-failed: database unavailable";
            errorMessage = "store-failed: " + storeFailuresInARow + " consecutive database errors";
          }
          continue;
        }
        Outcome o =
            notSale
                ? Outcome.NOT_SALE
                : result instanceof DetailResult.Error ? Outcome.ERROR : Outcome.FETCHED;
        results.put(
            id,
            new ListingResult(
                id,
                code,
                o,
                kind(result),
                message,
                outcome.statusBefore(),
                outcome.statusAfter(),
                lastDetailStatus(id),
                outcome.changed(),
                !descriptionBefore.equals(description(id))));
      }
    } finally {
      MDC.remove(DefaultPoliteHttpClient.MDC_RUN);
    }
    if (status == RunStatus.COMPLETE && errors > 0) {
      status = RunStatus.PARTIAL;
      reason = "detail-errors: " + errors;
    }
    int requests = session.requestsMade();
    runs.finish(
        runId,
        lifecycle.now(),
        new RunCounters(
            status,
            null,
            applied,
            0,
            changed,
            attempted,
            0,
            requests,
            errors,
            0,
            reason,
            errorMessage));
    log.info(
        "refetch source={} run={} status={} listings={} attempted={} applied={} changed={}"
            + " errors={} requests={} reason=\"{}\" why=\"{}\"",
        code,
        runId,
        status,
        refs.size(),
        attempted,
        applied,
        changed,
        errors,
        requests,
        reason,
        oneLine(why));
    return new SourceRun(
        code, runId, status.name(), attempted, applied, changed, errors, requests, reason);
  }

  private static String kind(DetailResult r) {
    return switch (r) {
      case DetailResult.Active a -> "ACTIVE";
      case DetailResult.Inactive i -> "INACTIVE";
      case DetailResult.NotFound n -> "NOT_FOUND";
      case DetailResult.Sold s -> "SOLD";
      case DetailResult.Error e -> "ERROR";
    };
  }

  private Map<Long, Target> load(List<Long> ids) {
    Map<Long, Target> found = new LinkedHashMap<>();
    jdbc.sql("select id, source, external_id, url, property_type from listing where id in (:ids)")
        .param("ids", ids)
        .query((rs, n) -> {
          long id = rs.getLong("id");
          PropertyType type;
          try {
            type = PropertyType.valueOf(rs.getString("property_type"));
          } catch (IllegalArgumentException | NullPointerException e) {
            type = PropertyType.UNKNOWN;
          }
          return new Target(
              new ListingRef(id, rs.getString("external_id"), rs.getString("url"), type),
              rs.getString("source"));
        })
        .list()
        .forEach(t -> found.put(t.ref().listingId(), t));
    return found;
  }

  private Optional<String> description(long listingId) {
    return jdbc.sql("select description_text from listing_detail where listing_id = :id")
        .param("id", listingId)
        .query((rs, n) -> Optional.ofNullable(rs.getString(1)))
        .optional()
        .flatMap(o -> o);
  }

  private String lastDetailStatus(long listingId) {
    return jdbc.sql("select last_detail_status from listing where id = :id")
        .param("id", listingId)
        .query((rs, n) -> rs.getString(1))
        .optional()
        .orElse(null);
  }

  private static String oneLine(String s) {
    return s.replaceAll("[\\r\\n\\t]+", " ");
  }
}
