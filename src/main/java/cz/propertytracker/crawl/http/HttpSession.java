package cz.propertytracker.crawl.http;

import java.net.URI;

/**
 * A capped, paced view of {@link PoliteHttpClient} for one run. Not shared between runs.
 *
 * <p>Returned, not thrown: 2xx, 3xx (when not following, or the final hop), 404 and 410. Thrown:
 * {@link SourceBlockedException} on 403/429; {@link FetchFailedException} after the retries for IO
 * errors, timeouts and 5xx are used up, and at once for any other 4xx; {@link
 * RobotsDisallowedException}, {@link HostNotAllowedException} and {@link
 * RequestBudgetExceededException} before any I/O.
 */
public interface HttpSession {

  /** GET with {@link FetchOptions#DEFAULT} (follow redirects, no extra headers). */
  HttpResponse get(URI u);

  /** GET with explicit options. */
  HttpResponse get(URI u, FetchOptions o);

  /**
   * Requests sent so far by this session: every attempt, retry and redirect hop; robots.txt fetches
   * excluded.
   */
  int requestsMade();
}
