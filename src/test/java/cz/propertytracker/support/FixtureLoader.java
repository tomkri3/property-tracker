package cz.propertytracker.support;

import cz.propertytracker.crawl.http.HttpResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads saved pages from {@code src/test/resources/fixtures/<source>/<name>} (on the test classpath
 * as {@code fixtures/<source>/<name>}) into an {@link HttpResponse}.
 *
 * <p>An optional sidecar gives the status and headers: {@code <stem>.headers}, where the stem is
 * the name without its extension ({@code detail_flat.html} -> {@code detail_flat.headers}, the
 * layout package 0F uses), or {@code <name>.headers}. A <b>headers-only</b> fixture (a recorded
 * redirect such as {@code list_byty_p71.headers}) has no body file: load it by its stem, {@code
 * load("idnes", "list_byty_p71")}, and the body is empty. Format, one item per line; blank lines
 * and lines starting with {@code #} are ignored:
 *
 * <pre>
 * HTTP/1.1 301 Moved Permanently      (status line; "HTTP/2 404" or a bare "404" also work)
 * Content-Type: text/html; charset=utf-8
 * Location: https://reality.idnes.cz/detail/...
 * Last-Modified: Tue, 09 Dec 2026 10:00:00 GMT
 * X-Robots-Tag: unavailable_after: 2027-02-07
 * X-Fixture-Url: https://reality.idnes.cz/s/prodej/byty/moravskoslezsky-kraj/   (optional)
 * </pre>
 *
 * If the sidecar holds several status lines (a recorded redirect chain), the last block wins.
 * {@code X-Fixture-Url} becomes the request URI and is not returned as a header. Without a sidecar
 * the status is 200 and there are no headers.
 */
public final class FixtureLoader {

  /** Pseudo-header in a sidecar naming the URL the fixture was fetched from. */
  public static final String FIXTURE_URL_HEADER = "X-Fixture-Url";

  private static final Pattern STATUS_LINE = Pattern.compile("^(?:HTTP/\\S+\\s+)?(\\d{3})\\b.*$");

  private FixtureLoader() {}

  /** The fixture as a response; the request URI is the sidecar's X-Fixture-Url or a dummy. */
  public static HttpResponse load(String source, String name) {
    return load(source, name, null);
  }

  /**
   * The fixture as a response for {@code requestUri} (null: X-Fixture-Url or a dummy). A
   * headers-only fixture (sidecar but no body file) gets an empty body.
   */
  public static HttpResponse load(String source, String name, URI requestUri) {
    Optional<Sidecar> found = sidecar(source, name);
    boolean headersOnly =
        name.endsWith(".headers") || (found.isPresent() && !bodyExists(source, name));
    byte[] body = headersOnly ? new byte[0] : bytes(source, name);
    Sidecar sidecar = found.orElse(new Sidecar(200, Map.of(), null));
    URI uri = requestUri;
    if (uri == null) {
      uri =
          sidecar.url() != null
              ? URI.create(sidecar.url())
              : URI.create("http://localhost/fixtures/" + source + "/" + name);
    }
    return new HttpResponse(sidecar.status(), uri, uri, List.of(), sidecar.headers(), body);
  }

  /** The raw bytes of a fixture. */
  public static byte[] bytes(String source, String name) {
    String path = path(source, name);
    try (InputStream in = open(path)) {
      if (in == null) {
        throw new IllegalArgumentException("fixture not found on the test classpath: " + path);
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** A fixture decoded as UTF-8 (use {@link #load} to honour the sidecar charset). */
  public static String text(String source, String name) {
    return new String(bytes(source, name), StandardCharsets.UTF_8);
  }

  /** True if the fixture exists on the test classpath (a body file or a headers-only sidecar). */
  public static boolean exists(String source, String name) {
    return bodyExists(source, name) || sidecarPath(source, name).isPresent();
  }

  /** The parsed sidecar of a fixture ({@code <stem>.headers} or {@code <name>.headers}), if any. */
  public static Optional<Sidecar> sidecar(String source, String name) {
    Optional<String> path = sidecarPath(source, name);
    if (path.isEmpty()) {
      return Optional.empty();
    }
    try (InputStream in = open(path.get())) {
      return Optional.of(parseSidecar(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static boolean bodyExists(String source, String name) {
    return FixtureLoader.class.getClassLoader().getResource(path(source, name)) != null;
  }

  /** {@code <stem>.headers} (0F layout) first, then {@code <name>.headers}. */
  private static Optional<String> sidecarPath(String source, String name) {
    String full = path(source, name);
    int slash = full.lastIndexOf('/');
    int dot = full.lastIndexOf('.');
    List<String> candidates = new ArrayList<>();
    if (dot > slash + 1 && !full.endsWith(".headers")) {
      candidates.add(full.substring(0, dot) + ".headers");
    }
    candidates.add(full.endsWith(".headers") ? full : full + ".headers");
    for (String candidate : candidates) {
      if (FixtureLoader.class.getClassLoader().getResource(candidate) != null) {
        return Optional.of(candidate);
      }
    }
    return Optional.empty();
  }

  /** Parses sidecar text; see the class comment for the format. */
  public static Sidecar parseSidecar(String text) {
    int status = 200;
    String url = null;
    Map<String, List<String>> headers = new LinkedHashMap<>();
    for (String raw : text.split("\\R")) {
      String line = raw.strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      Matcher m = STATUS_LINE.matcher(line);
      if (!line.contains(":") && m.matches()) {
        status = Integer.parseInt(m.group(1));
        headers.clear();
        continue;
      }
      int colon = line.indexOf(':');
      if (colon <= 0) {
        throw new IllegalArgumentException("not a header line in sidecar: " + line);
      }
      String name = line.substring(0, colon).strip();
      String value = line.substring(colon + 1).strip();
      if (name.equalsIgnoreCase(FIXTURE_URL_HEADER)) {
        url = value;
      } else if (name.equalsIgnoreCase("Status")) {
        status = Integer.parseInt(value.split("\\s+")[0]);
      } else {
        headers.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
      }
    }
    return new Sidecar(status, headers, url);
  }

  private static String path(String source, String name) {
    if (source.contains("..") || name.contains("..")) {
      throw new IllegalArgumentException("no '..' in fixture paths");
    }
    return "fixtures/" + source + "/" + name;
  }

  private static InputStream open(String path) {
    return FixtureLoader.class.getClassLoader().getResourceAsStream(path);
  }

  /**
   * A parsed {@code .headers} sidecar.
   *
   * @param status HTTP status
   * @param headers response headers in file order
   * @param url the X-Fixture-Url value, or null
   */
  public record Sidecar(int status, Map<String, List<String>> headers, String url) {}
}
