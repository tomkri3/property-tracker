package cz.propertytracker.watchlist;

import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.crawl.http.DefaultPoliteHttpClient;
import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.HttpSession;
import cz.propertytracker.crawl.http.PoliteHttpClient;
import cz.propertytracker.crawl.http.RequestBudgetExceededException;
import cz.propertytracker.crawl.http.SourceBlockedException;
import cz.propertytracker.listing.ListingLifecycleService;
import cz.propertytracker.privacy.Pseudonymizer;
import cz.propertytracker.source.CrawlContext;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.common.SaleOffer;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Fetches the details of watched listings of one source and applies them through the lifecycle
 * (rule 7: price history, REMOVED, SOLD_CONFIRMED, top floor), recorded as one {@code crawl_run} of
 * kind WATCHLIST.
 *
 * <p>Each call opens its own {@link HttpSession} through the {@link PoliteHttpClient} ({@code
 * tracker.sources.<code>.request-cap}), so host policy, robots.txt and pacing apply as for crawls.
 * Exceptions are handled like the runner's detail queue: a block (403/429) stops the batch
 * (FAILED), the request cap stops it (PARTIAL), a failed fetch, a robots or host-policy refusal or
 * any other adapter exception is applied as {@link DetailResult.Error}. The caller decides whether
 * the source may be fetched at all ({@link WatchlistPolicy}).
 */
@Component
public class WatchlistFetcher {

  /** Start of the outcome of an Error result. */
  static final String ERROR = "error: ";

  /** Request cap of a source without {@code tracker.sources.<code>} settings. */
  static final int FALLBACK_REQUEST_CAP = 20;

  private static final Logger log = LoggerFactory.getLogger(WatchlistFetcher.class);

  /**
   * Outcome of one batch.
   *
   * @param runId the WATCHLIST {@code crawl_run}
   * @param status COMPLETE, PARTIAL or FAILED
   * @param outcomes per listing id: {@code fetched}, {@code error: …} or {@code not fetched: …}
   */
  public record Report(
      String source,
      long runId,
      String status,
      int attempted,
      int applied,
      int changed,
      int errors,
      int requests,
      String reason,
      Map<Long, String> outcomes) {

    /** The outcome of one listing ({@code not fetched} if it was not in the batch). */
    public String outcome(long listingId) {
      return outcomes.getOrDefault(listingId, "not fetched");
    }

    /** True if the listing's page turned out not to be a sale ({@link SaleOffer}, FIX-B). */
    public boolean notASale(long listingId) {
      return outcome(listingId).startsWith(ERROR + SaleOffer.NOT_A_SALE);
    }
  }

  /** The {@link CrawlContext} of a watchlist batch: the session, no partitions, no page limit. */
  record RunContext(HttpSession http, Pseudonymizer pseudonymizer, Instant runStartedAt)
      implements CrawlContext {

    @Override
    public String pseudonymize(String rawId) {
      return pseudonymizer.pseudonymize(rawId);
    }

    @Override
    public OptionalInt previousSiteTotal(Partition p) {
      return OptionalInt.empty();
    }

    @Override
    public int maxPages() {
      return Integer.MAX_VALUE;
    }
  }

  private final SourceRegistry registry;
  private final PoliteHttpClient http;
  private final ListingLifecycleService lifecycle;
  private final WatchlistRunRepository runs;
  private final Pseudonymizer pseudonymizer;

  public WatchlistFetcher(
      SourceRegistry registry,
      PoliteHttpClient http,
      ListingLifecycleService lifecycle,
      WatchlistRunRepository runs,
      Pseudonymizer pseudonymizer) {
    this.registry = registry;
    this.http = http;
    this.lifecycle = lifecycle;
    this.runs = runs;
    this.pseudonymizer = pseudonymizer;
  }

  /** Fetches and applies the details of {@code refs}, in order, as one WATCHLIST run. */
  public Report fetch(SourceAdapter adapter, List<ListingRef> refs) {
    String code = adapter.code();
    Instant start = lifecycle.now();
    long runId = runs.create(code, start);
    HttpSession session = http.openSession(code, requestCap(code));
    CrawlContext ctx = new RunContext(session, pseudonymizer, start);
    Map<Long, String> outcomes = new LinkedHashMap<>();
    int attempted = 0;
    int applied = 0;
    int changed = 0;
    int errors = 0;
    String status = "COMPLETE";
    String reason = null;
    String errorMessage = null;
    MDC.put(DefaultPoliteHttpClient.MDC_RUN, String.valueOf(runId));
    try {
      for (ListingRef ref : refs) {
        if (reason != null) {
          outcomes.put(ref.listingId(), "not fetched: " + reason);
          continue;
        }
        if (Thread.currentThread().isInterrupted()) {
          status = "PARTIAL";
          reason = "interrupted";
          outcomes.put(ref.listingId(), "not fetched: " + reason);
          continue;
        }
        attempted++;
        DetailResult result;
        try {
          result = adapter.fetchDetail(ref, ctx);
          if (result == null) {
            result = new DetailResult.Error("adapter returned null", null);
          }
        } catch (SourceBlockedException e) {
          status = "FAILED";
          reason = "source-blocked: HTTP " + e.status();
          errorMessage = e.getMessage();
          errors++;
          outcomes.put(ref.listingId(), "failed: " + reason);
          continue;
        } catch (RequestBudgetExceededException e) {
          attempted--;
          status = "PARTIAL";
          reason = "request-cap: " + e.requestCap();
          outcomes.put(ref.listingId(), "not fetched: " + reason);
          continue;
        } catch (FetchFailedException e) {
          result = new DetailResult.Error(String.valueOf(e.getMessage()), e.lastStatus());
        } catch (RuntimeException e) {
          result = new DetailResult.Error(String.valueOf(e), null);
        }
        if (result instanceof DetailResult.Error e) {
          errors++;
          outcomes.put(ref.listingId(), ERROR + e.message());
        } else {
          outcomes.put(ref.listingId(), "fetched");
        }
        try {
          ListingLifecycleService.DetailOutcome outcome = lifecycle.applyDetail(ref, result);
          applied++;
          if (outcome.changed()) {
            changed++;
          }
        } catch (RuntimeException e) {
          errors++;
          outcomes.put(ref.listingId(), "error: not applied");
          log.warn("watchlist listing={} could not be applied: {}", ref.listingId(), e.toString());
        }
      }
    } finally {
      MDC.remove(DefaultPoliteHttpClient.MDC_RUN);
    }
    if ("COMPLETE".equals(status) && errors > 0) {
      status = "PARTIAL";
      reason = "detail-errors: " + errors;
    }
    int requests = session.requestsMade();
    runs.finish(
        runId,
        lifecycle.now(),
        new WatchlistRunRepository.Counters(
            status, applied, changed, attempted, requests, errors, reason, errorMessage));
    log.info(
        "watchlist source={} run={} status={} listings={} attempted={} applied={} changed={}"
            + " errors={} requests={} reason=\"{}\"",
        code,
        runId,
        status,
        refs.size(),
        attempted,
        applied,
        changed,
        errors,
        requests,
        reason);
    return new Report(
        code,
        runId,
        status,
        attempted,
        applied,
        changed,
        errors,
        requests,
        reason,
        Map.copyOf(outcomes));
  }

  private int requestCap(String code) {
    try {
      return registry.settings(code).requestCap();
    } catch (IllegalArgumentException e) {
      return FALLBACK_REQUEST_CAP;
    }
  }
}
