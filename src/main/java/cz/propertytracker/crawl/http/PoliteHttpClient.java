package cz.propertytracker.crawl.http;

/**
 * The only way the application talks to external sites. Implemented by package 0B; behaviour
 * (pacing, retries, robots, redirects, host policy) is specified in docs/CONTRACTS.md.
 */
public interface PoliteHttpClient {

  /**
   * Opens a session for one run of one source.
   *
   * @param source the adapter code, e.g. {@code "idnes"}; the session may fetch only that adapter's
   *     hosts, subject to the host policy
   * @param requestCap the most requests the session may send; the next one throws {@link
   *     RequestBudgetExceededException}
   */
  HttpSession openSession(String source, int requestCap);
}
