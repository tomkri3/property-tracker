package cz.propertytracker.crawl;

/**
 * A crawl could not be started. {@link #reason()} tells the API which answer to give: 400 for
 * {@code UNKNOWN_SOURCE}, {@code SOURCE_DISABLED} and {@code UNSUPPORTED_MODE}, 409 for {@code
 * BUSY}.
 */
public class CrawlRejectedException extends RuntimeException {

  /** Why the crawl was not started. */
  public enum Reason {
    UNKNOWN_SOURCE,
    SOURCE_DISABLED,
    UNSUPPORTED_MODE,
    BUSY
  }

  private final Reason reason;

  public CrawlRejectedException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
