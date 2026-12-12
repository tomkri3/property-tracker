package cz.propertytracker.crawl.http;

import java.net.URI;

/**
 * The host policy forbids the URI's host for this session (disabled source, a host outside the
 * adapter's {@code hosts()}, or not in {@code tracker.http.allowed-hosts}). Thrown before any I/O.
 */
public class HostNotAllowedException extends RuntimeException {

  private final String host;
  private final URI uri;

  public HostNotAllowedException(String host, URI uri) {
    super("host not allowed: " + host + " (" + uri + ")");
    this.host = host;
    this.uri = uri;
  }

  public String host() {
    return host;
  }

  public URI uri() {
    return uri;
  }
}
