package cz.propertytracker.crawl.http;

import java.net.URI;

/**
 * One HTTP request sent by {@link DefaultPoliteHttpClient}, as logged. Delivered to listeners
 * ({@link DefaultPoliteHttpClient#addListener}) for tests and the live harness.
 *
 * @param source session source code
 * @param run run id from the MDC key {@value DefaultPoliteHttpClient#MDC_RUN}, or null
 * @param origin {@code scheme://host:port}
 * @param uri requested URI
 * @param status HTTP status, or null when no response arrived
 * @param startNanos {@link System#nanoTime()} when the request was sent
 * @param endNanos {@link System#nanoTime()} when the response body was read (or the request failed)
 * @param bytes decoded body length
 * @param attempt try number, from 1
 * @param maxAttempts tries allowed for this request
 * @param hop redirect hop, from 0
 * @param robots true for a robots.txt fetch (paced, not counted against the session cap)
 * @param error exception text when no response arrived, else null
 */
public record RequestEvent(
    String source,
    String run,
    String origin,
    URI uri,
    Integer status,
    long startNanos,
    long endNanos,
    int bytes,
    int attempt,
    int maxAttempts,
    int hop,
    boolean robots,
    String error) {

  /** Duration of the exchange in milliseconds. */
  public long millis() {
    return (endNanos - startNanos) / 1_000_000;
  }
}
