package cz.propertytracker.crawl.http;

/** The session's request cap is used up. Thrown before the request that would exceed it. */
public class RequestBudgetExceededException extends RuntimeException {

  private final String source;
  private final int requestCap;

  public RequestBudgetExceededException(String source, int requestCap) {
    super("request cap of " + requestCap + " reached for source " + source);
    this.source = source;
    this.requestCap = requestCap;
  }

  public String source() {
    return source;
  }

  public int requestCap() {
    return requestCap;
  }
}
