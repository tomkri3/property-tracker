package cz.propertytracker.crawl.http;

import java.net.URI;

/**
 * A request failed for good: retries for IO errors, timeouts and 5xx are used up, an unexpected 4xx
 * (other than 403, 404, 410, 429) came back, or a redirect chain was too long.
 */
public class FetchFailedException extends RuntimeException {

  private final URI uri;
  private final Integer lastStatus;

  public FetchFailedException(URI uri, Integer lastStatus, String message, Throwable cause) {
    super(
        message + " (" + uri + (lastStatus == null ? "" : ", last HTTP " + lastStatus) + ")",
        cause);
    this.uri = uri;
    this.lastStatus = lastStatus;
  }

  public URI uri() {
    return uri;
  }

  /** The last HTTP status received, or null if no response arrived. */
  public Integer lastStatus() {
    return lastStatus;
  }
}
