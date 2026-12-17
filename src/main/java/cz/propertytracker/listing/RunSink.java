package cz.propertytracker.listing;

import cz.propertytracker.source.ListingSink;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.UpsertOutcome;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

/**
 * The {@link ListingSink} of one crawl run (one source and partition). Deduplicates by external ID
 * within the run ({@link UpsertOutcome#DUPLICATE_IN_RUN}, nothing else happens) and counts the
 * outcomes for {@code crawl_run}.
 *
 * <p>A summary that cannot be stored (a database error) is logged and counted in {@link #errors()};
 * the sink returns UNCHANGED and the runner downgrades the run to PARTIAL, so a listing that failed
 * to store is never marked MISSING because of it. After {@value #MAX_CONSECUTIVE_STORE_FAILURES}
 * failures in a row the database is taken to be gone: the sink throws {@link StoreFailedException}
 * (again for every later summary, without touching the database), and the runner ends the run as
 * FAILED instead of letting the adapter crawl on into a dead database. Used by one thread at a
 * time.
 */
public final class RunSink implements ListingSink {

  /** Store failures in a row after which the run is aborted. */
  public static final int MAX_CONSECUTIVE_STORE_FAILURES = 5;

  /** The database failed {@value #MAX_CONSECUTIVE_STORE_FAILURES} times in a row. */
  public static final class StoreFailedException extends RuntimeException {
    StoreFailedException(int failures, Throwable last) {
      super(
          "store-failed: "
              + failures
              + " consecutive database errors, last: "
              + (last == null ? "-" : last.getClass().getSimpleName()),
          last);
    }
  }

  private static final Logger log = LoggerFactory.getLogger(RunSink.class);

  private final ListingLifecycleService service;
  private final ListingLifecycleService.CrawlScope scope;
  private final Set<String> accepted = new HashSet<>();
  private int created;
  private int changed;
  private int unchanged;
  private int duplicates;
  private int errors;
  private int consecutiveFailures;
  private StoreFailedException aborted;

  RunSink(ListingLifecycleService service, ListingLifecycleService.CrawlScope scope) {
    this.service = service;
    this.scope = scope;
  }

  @Override
  public UpsertOutcome accept(ListingSummary s) {
    if (aborted != null) {
      throw aborted;
    }
    if (s == null) {
      errors++;
      return UpsertOutcome.UNCHANGED;
    }
    if (accepted.contains(s.externalId())) {
      duplicates++;
      return UpsertOutcome.DUPLICATE_IN_RUN;
    }
    UpsertOutcome outcome;
    try {
      outcome = service.upsertFromCrawl(scope, s);
    } catch (DataAccessException | TransactionException | IllegalStateException e) {
      errors++;
      consecutiveFailures++;
      log.warn(
          "sink run={} source={} externalId={} not stored ({} in a row): {}",
          scope.runId(),
          scope.source(),
          s.externalId(),
          consecutiveFailures,
          e.toString());
      if (consecutiveFailures >= MAX_CONSECUTIVE_STORE_FAILURES) {
        aborted = new StoreFailedException(consecutiveFailures, e);
        log.error(
            "sink run={} source={} aborted: {}",
            scope.runId(),
            scope.source(),
            aborted.getMessage());
        throw aborted;
      }
      return UpsertOutcome.UNCHANGED;
    }
    consecutiveFailures = 0;
    accepted.add(s.externalId());
    switch (outcome) {
      case NEW -> created++;
      case CHANGED -> changed++;
      case UNCHANGED -> unchanged++;
      case DUPLICATE_IN_RUN -> duplicates++;
    }
    return outcome;
  }

  /** The scope this sink writes for. */
  public ListingLifecycleService.CrawlScope scope() {
    return scope;
  }

  /** Distinct listings stored (NEW + CHANGED + UNCHANGED). */
  public int seen() {
    return created + changed + unchanged;
  }

  public int created() {
    return created;
  }

  public int changed() {
    return changed;
  }

  public int unchanged() {
    return unchanged;
  }

  public int duplicates() {
    return duplicates;
  }

  /** Summaries that could not be stored. */
  public int errors() {
    return errors;
  }

  /** The abort after too many store failures in a row, or null. */
  public StoreFailedException aborted() {
    return aborted;
  }
}
