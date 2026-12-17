package cz.propertytracker.source;

import cz.propertytracker.crawl.http.HttpSession;
import java.time.Instant;
import java.util.OptionalInt;

/** Per-run services the runner hands to an adapter. Implemented by package 0B. */
public interface CrawlContext {

  /** The run's HTTP session: paced, robots-checked and capped. The only way to fetch. */
  HttpSession http();

  /**
   * HMAC-SHA256 of {@code rawId} keyed with {@code TRACKER_HASH_SALT}, as lower-case hex. Use it
   * for seller grouping IDs (bazos user_id / phone_id); never store or log the raw value.
   */
  String pseudonymize(String rawId);

  /** When this run started; the reference time for "seen in this run". */
  Instant runStartedAt();

  /**
   * {@code site_total} of the most recent COMPLETE run of this source and partition; empty if there
   * is none. Adapters may use it as a plausibility guard (e.g. sreality ±20%).
   */
  OptionalInt previousSiteTotal(Partition p);

  /**
   * The most list pages this crawl may fetch per partition; {@link Integer#MAX_VALUE} when
   * unlimited. An adapter that stops because of it returns {@code reachedEnd = false} and {@code
   * incompleteReason = "max-pages"}.
   */
  int maxPages();
}
