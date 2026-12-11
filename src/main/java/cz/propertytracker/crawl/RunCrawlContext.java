package cz.propertytracker.crawl;

import cz.propertytracker.crawl.http.HttpSession;
import cz.propertytracker.privacy.Pseudonymizer;
import cz.propertytracker.source.CrawlContext;
import cz.propertytracker.source.Partition;
import java.time.Instant;
import java.util.OptionalInt;
import java.util.function.Function;

/**
 * The {@link CrawlContext} the runner hands to an adapter.
 *
 * @param http the run's session
 * @param pseudonymizer backs {@link #pseudonymize}
 * @param runStartedAt start of the run
 * @param previousSiteTotals {@code site_total} of the latest COMPLETE run per partition
 * @param maxPages {@code tracker.sources.<code>.max-pages}, else {@link Integer#MAX_VALUE}
 */
record RunCrawlContext(
    HttpSession http,
    Pseudonymizer pseudonymizer,
    Instant runStartedAt,
    Function<Partition, OptionalInt> previousSiteTotals,
    int maxPages)
    implements CrawlContext {

  @Override
  public String pseudonymize(String rawId) {
    return pseudonymizer.pseudonymize(rawId);
  }

  @Override
  public OptionalInt previousSiteTotal(Partition p) {
    return previousSiteTotals.apply(p);
  }
}
