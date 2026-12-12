package cz.propertytracker.crawl.testing;

import cz.propertytracker.crawl.http.HttpSession;
import cz.propertytracker.privacy.Pseudonymizer;
import cz.propertytracker.source.CrawlContext;
import cz.propertytracker.source.Partition;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;

/**
 * A {@link CrawlContext} for adapter unit tests: a given session, the test salt ({@code
 * test-hash-salt}, as in the test profile), a fixed run start, optional previous site totals and
 * page limit.
 *
 * <pre>{@code
 * CrawlContext ctx = TestCrawlContext.of(session).withMaxPages(1).withPreviousSiteTotal(p, 1697);
 * }</pre>
 */
public final class TestCrawlContext implements CrawlContext {

  /** The salt of the test profile. */
  public static final String TEST_SALT = "test-hash-salt";

  private final HttpSession http;
  private final Pseudonymizer pseudonymizer = new Pseudonymizer(TEST_SALT);
  private final Instant runStartedAt;
  private final Map<Partition, Integer> previous = new HashMap<>();
  private int maxPages = Integer.MAX_VALUE;

  private TestCrawlContext(HttpSession http, Instant runStartedAt) {
    this.http = http;
    this.runStartedAt = runStartedAt;
  }

  /** A context over {@code http} that started at 2026-12-10T10:00:00Z. */
  public static TestCrawlContext of(HttpSession http) {
    return new TestCrawlContext(http, Instant.parse("2026-12-10T10:00:00Z"));
  }

  /** Sets {@link #maxPages()}. */
  public TestCrawlContext withMaxPages(int maxPages) {
    this.maxPages = maxPages;
    return this;
  }

  /** Sets {@link #previousSiteTotal(Partition)} for one partition. */
  public TestCrawlContext withPreviousSiteTotal(Partition p, int total) {
    previous.put(p, total);
    return this;
  }

  @Override
  public HttpSession http() {
    return http;
  }

  @Override
  public String pseudonymize(String rawId) {
    return pseudonymizer.pseudonymize(rawId);
  }

  @Override
  public Instant runStartedAt() {
    return runStartedAt;
  }

  @Override
  public OptionalInt previousSiteTotal(Partition p) {
    Integer total = previous.get(p);
    return total == null ? OptionalInt.empty() : OptionalInt.of(total);
  }

  @Override
  public int maxPages() {
    return maxPages;
  }
}
