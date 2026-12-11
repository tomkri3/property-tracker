package cz.propertytracker.crawl.testing;

import cz.propertytracker.crawl.http.FetchOptions;
import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.http.HttpSession;
import cz.propertytracker.crawl.http.RequestBudgetExceededException;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * An {@link HttpSession} for adapter unit tests that serves saved fixtures by URI, no network.
 * Follows redirects among the registered URIs like the real client (a relative {@code Location} is
 * resolved; {@link FetchOptions#NO_REDIRECTS} returns the 3xx). An unregistered URI answers 404
 * with an empty body (or use {@link #otherwise}).
 *
 * <pre>{@code
 * FakeHttpSession http = new FakeHttpSession()
 *     .on("https://reality.idnes.cz/s/prodej/byty/moravskoslezsky-kraj/", "idnes", "list_byty_p0.html")
 *     .on("https://reality.idnes.cz/s/prodej/byty/moravskoslezsky-kraj/?page=71", "idnes", "list_byty_p71");
 * CrawlContext ctx = TestCrawlContext.of(http);
 * }</pre>
 *
 * The real client's pacing, robots and retries are tested in package 0B; adapter tests that want
 * them use WireMock and {@code DefaultPoliteHttpClient} instead.
 */
public final class FakeHttpSession implements HttpSession {

  private final Map<URI, Function<URI, HttpResponse>> routes = new LinkedHashMap<>();
  private final List<URI> requested = new ArrayList<>();
  private Function<URI, HttpResponse> otherwise =
      uri -> new HttpResponse(404, uri, uri, List.of(), Map.of(), new byte[0]);
  private int cap = Integer.MAX_VALUE;
  private int maxRedirects = 5;

  /** Serves fixture {@code fixtures/<source>/<name>} (with its sidecar) for {@code uri}. */
  public FakeHttpSession on(String uri, String source, String name) {
    URI u = URI.create(uri);
    routes.put(u, requestUri -> FixtureLoader.load(source, name, requestUri));
    return this;
  }

  /** Serves a computed response for {@code uri}. */
  public FakeHttpSession on(String uri, Function<URI, HttpResponse> response) {
    routes.put(URI.create(uri), response);
    return this;
  }

  /** The response for unregistered URIs (default: 404, empty body). */
  public FakeHttpSession otherwise(Function<URI, HttpResponse> response) {
    this.otherwise = response;
    return this;
  }

  /** Throws {@link RequestBudgetExceededException} once {@code cap} requests were made. */
  public FakeHttpSession cap(int cap) {
    this.cap = cap;
    return this;
  }

  @Override
  public HttpResponse get(URI u) {
    return get(u, FetchOptions.DEFAULT);
  }

  @Override
  public synchronized HttpResponse get(URI u, FetchOptions o) {
    FetchOptions options = o == null ? FetchOptions.DEFAULT : o;
    URI current = u;
    List<URI> redirects = new ArrayList<>();
    for (int hop = 0; ; hop++) {
      if (requested.size() >= cap) {
        throw new RequestBudgetExceededException("test", cap);
      }
      requested.add(current);
      HttpResponse r = Optional.ofNullable(routes.get(current)).orElse(otherwise).apply(current);
      Optional<String> location = r.header("Location");
      boolean redirect = r.status() >= 300 && r.status() < 400 && location.isPresent();
      if (redirect && options.followRedirects() && hop < maxRedirects) {
        current = current.resolve(location.get());
        redirects.add(current);
        continue;
      }
      return new HttpResponse(r.status(), u, current, redirects, r.headers(), r.body());
    }
  }

  @Override
  public synchronized int requestsMade() {
    return requested.size();
  }

  /** Every URI requested, redirect hops included, in order. */
  public synchronized List<URI> requested() {
    return List.copyOf(requested);
  }
}
