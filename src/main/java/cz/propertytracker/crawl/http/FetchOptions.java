package cz.propertytracker.crawl.http;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-request options.
 *
 * @param followRedirects follow 3xx inside the client (each hop paced and robots-checked); when
 *     false a 3xx is returned with its {@code Location} header
 * @param headers extra request headers (e.g. {@code Accept}); {@code User-Agent} and {@code
 *     Accept-Encoding} are set by the client and cannot be overridden
 */
public record FetchOptions(boolean followRedirects, Map<String, String> headers) {

  /** Follow redirects, no extra headers. */
  public static final FetchOptions DEFAULT = new FetchOptions(true, Map.of());

  /** Return 3xx responses as they are. */
  public static final FetchOptions NO_REDIRECTS = new FetchOptions(false, Map.of());

  public FetchOptions {
    headers = headers == null ? Map.of() : Map.copyOf(headers);
  }

  /** A copy with one more request header. */
  public FetchOptions withHeader(String name, String value) {
    Map<String, String> copy = new LinkedHashMap<>(headers);
    copy.put(name, value);
    return new FetchOptions(followRedirects, copy);
  }
}
