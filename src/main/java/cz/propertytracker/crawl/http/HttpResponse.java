package cz.propertytracker.crawl.http;

import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * A response as returned by {@link HttpSession}. The body is already decompressed.
 *
 * @param status HTTP status of the final response
 * @param requestUri the URI passed to {@code get}
 * @param finalUri the URI of the final response ({@code requestUri} if no redirect was followed)
 * @param redirects the {@code Location} targets followed, in order; empty if none; when non-empty
 *     the last element equals {@code finalUri}
 * @param headers response headers of the final response; keys are case-insensitive
 * @param body raw body bytes, never null (empty for no body); do not mutate
 */
public record HttpResponse(
    int status,
    URI requestUri,
    URI finalUri,
    List<URI> redirects,
    Map<String, List<String>> headers,
    byte[] body) {

  public HttpResponse {
    Objects.requireNonNull(requestUri, "requestUri");
    finalUri = finalUri == null ? requestUri : finalUri;
    redirects = redirects == null ? List.of() : List.copyOf(redirects);
    TreeMap<String, List<String>> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    if (headers != null) {
      headers.forEach((name, values) -> {
        if (name != null && values != null) {
          copy.computeIfAbsent(name, k -> new ArrayList<>()).addAll(values);
        }
      });
    }
    copy.replaceAll((name, values) -> List.copyOf(values));
    headers = Collections.unmodifiableMap(copy);
    body = body == null ? new byte[0] : body;
  }

  /** The body decoded with the {@code charset} of {@code Content-Type}, else UTF-8. */
  public String text() {
    return new String(body, charset());
  }

  /** The first value of a header, case-insensitive. */
  public Optional<String> header(String n) {
    List<String> values = headers.get(n);
    return values == null || values.isEmpty() ? Optional.empty() : Optional.of(values.getFirst());
  }

  private Charset charset() {
    return header("Content-Type")
        .flatMap(HttpResponse::charsetParameter)
        .flatMap(HttpResponse::lookupCharset)
        .orElse(StandardCharsets.UTF_8);
  }

  private static Optional<String> charsetParameter(String contentType) {
    for (String part : contentType.split(";")) {
      String p = part.strip();
      if (p.toLowerCase(Locale.ROOT).startsWith("charset=")) {
        return Optional.of(p.substring("charset=".length()).replace("\"", "").strip());
      }
    }
    return Optional.empty();
  }

  private static Optional<Charset> lookupCharset(String name) {
    try {
      return Optional.of(Charset.forName(name));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
