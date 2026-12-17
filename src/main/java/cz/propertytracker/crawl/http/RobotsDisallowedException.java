package cz.propertytracker.crawl.http;

import java.net.URI;

/** robots.txt disallows the URI (or a redirect hop) for our User-Agent. Thrown before any I/O. */
public class RobotsDisallowedException extends RuntimeException {

  private final URI uri;

  public RobotsDisallowedException(URI uri) {
    super("robots.txt disallows " + uri);
    this.uri = uri;
  }

  public URI uri() {
    return uri;
  }
}
