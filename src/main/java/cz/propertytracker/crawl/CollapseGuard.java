package cz.propertytracker.crawl;

import cz.propertytracker.listing.ListingLifecycleService;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.Partition;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Lifecycle rule 4, the collapse guard (FIX-B): a FULL or RECONCILE run that rule 4 found COMPLETE
 * is still refused (PARTIAL) when what it saw collapsed, so that a site answering "0 inzerátů", an
 * error page or a markup change can never mark a whole partition MISSING (rule 5) or reserved (rule
 * 9).
 *
 * <ul>
 *   <li><b>Empty</b>: the run stored no listing ({@code seen = 0}) while the partition still has
 *       ACTIVE listings. Reason {@code collapse-empty: …}.
 *   <li><b>Drop</b>: {@code seen} fell by more than {@code max-drop-pct} (default {@value
 *       #DEFAULT_MAX_DROP_PCT}) and by at least {@value #MIN_DROP} listings compared with the last
 *       COMPLETE run of the same source, partition and kind. Reason {@code collapse-drop: …}.
 * </ul>
 *
 * Either is accepted (COMPLETE) once the {@value #CONFIRM_RUNS} runs right before were refused by
 * the guard <b>at the same level</b>: their {@code seen} and this run's agree within {@value
 * #CONFIRM_TOLERANCE_PCT}% of the largest (at least one listing). A level that held for three runs
 * in a row is real, not a glitch (FIX-D: an empty partition is accepted too, and 100 → 60 → 60 → 3
 * is not accepted at 3, because 60 does not confirm 3).
 *
 * <p>The threshold is {@code tracker.sources.<code>.collapse-max-drop-pct}, else {@code
 * tracker.crawl.collapse-max-drop-pct}, else {@value #DEFAULT_MAX_DROP_PCT}. NEWEST runs are never
 * COMPLETE in a way that marks anything, so the guard leaves them alone.
 */
@Component
public class CollapseGuard {

  /** Default largest drop of {@code seen} (percent) a run may show and still be COMPLETE. */
  public static final double DEFAULT_MAX_DROP_PCT = 30.0;

  /** A drop smaller than this many listings never counts (tiny partitions move by one or two). */
  public static final int MIN_DROP = 5;

  /** Refused runs in a row after which the same level is accepted. */
  public static final int CONFIRM_RUNS = 2;

  /** How far (percent of the largest) the confirming runs' {@code seen} may differ (FIX-D). */
  public static final double CONFIRM_TOLERANCE_PCT = 10.0;

  /**
   * A finished run before the one being decided (newest first).
   *
   * @param reason its {@code incomplete_reason} (null for a COMPLETE run)
   * @param seen its {@code seen}, null if not recorded
   */
  public record PreviousRun(String reason, Integer seen) {

    boolean refusedByTheGuard() {
      return reason != null && (reason.startsWith(EMPTY + ":") || reason.startsWith(DROP + ":"));
    }
  }

  static final String EMPTY = "collapse-empty";
  static final String DROP = "collapse-drop";

  private static final Logger log = LoggerFactory.getLogger(CollapseGuard.class);

  private final Environment env;
  private final CrawlRunRepository runs;
  private final ListingLifecycleService lifecycle;

  public CollapseGuard(
      Environment env, CrawlRunRepository runs, ListingLifecycleService lifecycle) {
    this.env = env;
    this.runs = runs;
    this.lifecycle = lifecycle;
  }

  /** The threshold for {@code source} (see the class comment). */
  public double maxDropPct(String source) {
    Double global =
        env.getProperty("tracker.crawl.collapse-max-drop-pct", Double.class, DEFAULT_MAX_DROP_PCT);
    return env.getProperty(
        "tracker.sources." + source + ".collapse-max-drop-pct", Double.class, global);
  }

  /**
   * The decision after the guard: {@code d} unless it is COMPLETE and the run collapsed.
   *
   * @param runId the run being decided (excluded from the history)
   * @param seen distinct listings the run stored
   */
  CrawlRunner.Decision check(
      String source, Partition p, CrawlMode mode, long runId, CrawlRunner.Decision d, int seen) {
    if (d.status() != RunStatus.COMPLETE
        || (mode != CrawlMode.FULL && mode != CrawlMode.RECONCILE)) {
      return d;
    }
    String kind = mode.name();
    int active = seen == 0 ? lifecycle.activeCount(source, p) : 0;
    OptionalInt lastSeen = runs.lastCompleteSeen(source, p.key(), kind);
    List<PreviousRun> previous = runs.previousRuns(source, p.key(), kind, runId, CONFIRM_RUNS);
    String reason = reason(seen, active, lastSeen, previous, maxDropPct(source));
    if (reason == null) {
      return d;
    }
    log.warn(
        "crawl source={} partition={} mode={} run={} refused by the collapse guard: {}",
        source,
        p.key(),
        mode,
        runId,
        reason);
    return new CrawlRunner.Decision(RunStatus.PARTIAL, reason, null);
  }

  /**
   * The pure rule: why a run that rule 4 found COMPLETE collapsed, or null if it did not.
   *
   * @param seen listings the run stored
   * @param active ACTIVE listings of the partition (only asked when {@code seen} is 0)
   * @param lastCompleteSeen {@code seen} of the last COMPLETE run of the same kind, if any
   * @param previous the runs right before, newest first
   * @param maxDropPct the threshold in percent
   */
  static String reason(
      int seen,
      int active,
      OptionalInt lastCompleteSeen,
      List<PreviousRun> previous,
      double maxDropPct) {
    if (seen == 0 && active > 0) {
      if (confirmed(seen, previous)) {
        log.warn(
            "crawl collapse guard: 0 seen ({} active), as in the {} runs before; accepted",
            active,
            CONFIRM_RUNS);
        return null;
      }
      return EMPTY + ": 0 listings seen, the partition has " + active + " active";
    }
    if (lastCompleteSeen.isEmpty()) {
      return null;
    }
    int before = lastCompleteSeen.getAsInt();
    int drop = before - seen;
    if (drop < MIN_DROP || drop * 100.0 <= maxDropPct * before) {
      return null;
    }
    if (confirmed(seen, previous)) {
      log.warn(
          "crawl collapse guard: {} of {} seen, as in the {} runs before; accepted",
          seen,
          before,
          CONFIRM_RUNS);
      return null;
    }
    return String.format(
        Locale.ROOT,
        "%s: seen %d, the last complete run saw %d (-%.1f%%, max %.1f%%)",
        DROP,
        seen,
        before,
        drop * 100.0 / before,
        maxDropPct);
  }

  /**
   * True if the {@value #CONFIRM_RUNS} runs right before were refused by the guard and saw the same
   * level as this one: every {@code seen} within {@value #CONFIRM_TOLERANCE_PCT}% of the largest,
   * or at most one listing apart.
   */
  static boolean confirmed(int seen, List<PreviousRun> previous) {
    if (previous.size() < CONFIRM_RUNS) {
      return false;
    }
    int min = seen;
    int max = seen;
    for (PreviousRun run : previous.subList(0, CONFIRM_RUNS)) {
      if (!run.refusedByTheGuard() || run.seen() == null) {
        return false;
      }
      min = Math.min(min, run.seen());
      max = Math.max(max, run.seen());
    }
    return max - min <= Math.max(1.0, CONFIRM_TOLERANCE_PCT / 100.0 * max);
  }
}
