package cz.propertytracker.crawl.http;

import java.net.URI;
import java.time.Instant;

/**
 * The site answered 403 or 429: it is blocking us. The runner aborts the source's run as FAILED (no
 * missing-marking) and reports it. Adapters must never catch this.
 *
 * <p>The client then leaves the host alone until {@link #blockedUntil()}: a request to it in the
 * meantime throws this exception again, with the status of the original answer, without any I/O.
 */
public class SourceBlockedException extends RuntimeException {

  private final String host;
  private final int status;
  private final URI uri;
  private final Instant blockedUntil;

  public SourceBlockedException(String host, int status, URI uri) {
    this(host, status, uri, null);
  }

  /**
   * @param blockedUntil until when the client sends no request to {@code host}, or null
   */
  public SourceBlockedException(String host, int status, URI uri, Instant blockedUntil) {
    super(
        "blocked by "
            + host
            + ": HTTP "
            + status
            + " for "
            + uri
            + (blockedUntil == null
                ? ""
                : " (no request to this host until " + blockedUntil + ")"));
    this.host = host;
    this.status = status;
    this.uri = uri;
    this.blockedUntil = blockedUntil;
  }

  public String host() {
    return host;
  }

  public int status() {
    return status;
  }

  public URI uri() {
    return uri;
  }

  /** Until when the host is left alone, or null if unknown. */
  public Instant blockedUntil() {
    return blockedUntil;
  }
}
