package cz.propertytracker.support;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import cz.propertytracker.crawl.http.HttpResponse;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * WireMock helpers for adapter and HTTP-client tests. The server binds to 127.0.0.1 and its {@link
 * #baseUrl} uses the host name {@code localhost}, the only host the test profile allows.
 *
 * <pre>{@code
 * static WireMockServer wm = WireMockSupport.start();
 *
 * @DynamicPropertySource
 * static void props(DynamicPropertyRegistry r) {
 *   r.add("test.base-url", () -> WireMockSupport.baseUrl(wm));
 * }
 *
 * @Test
 * void parsesFirstPage() {
 *   WireMockSupport.stubAllowAllRobots(wm);
 *   WireMockSupport.stubFixture(wm, "/s/prodej/byty/moravskoslezsky-kraj/", "idnes", "list_byty_p0.html");
 *   ...
 * }
 * }</pre>
 *
 * Stop the server in an {@code @AfterAll}.
 */
public final class WireMockSupport {

  /** Headers that describe the stored transfer, not the content; never replayed. */
  private static final Set<String> DROPPED_HEADERS =
      Set.of("content-length", "transfer-encoding", "content-encoding", "connection");

  private WireMockSupport() {}

  /** Starts a WireMock server on a random port. */
  public static WireMockServer start() {
    WireMockServer server = new WireMockServer(options().dynamicPort().bindAddress("127.0.0.1"));
    server.start();
    return server;
  }

  /** {@code http://localhost:<port>}, without a trailing slash. */
  public static String baseUrl(WireMockServer server) {
    return "http://localhost:" + server.port();
  }

  /** Serves a fixture (body, status and sidecar headers) for GET {@code pathAndQuery}. */
  public static void stubFixture(
      WireMockServer server, String pathAndQuery, String source, String name) {
    server.stubFor(
        get(urlEqualTo(pathAndQuery)).willReturn(responseFor(FixtureLoader.load(source, name))));
  }

  /** A WireMock response replaying {@code response}'s status, headers and body. */
  public static ResponseDefinitionBuilder responseFor(HttpResponse response) {
    ResponseDefinitionBuilder builder = aResponse().withStatus(response.status());
    response
        .headers()
        .forEach((name, values) -> {
          if (!DROPPED_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
            builder.withHeader(name, values.toArray(String[]::new));
          }
        });
    return builder.withBody(response.body());
  }

  /** Serves {@code body} as /robots.txt. */
  public static void stubRobots(WireMockServer server, String body) {
    server.stubFor(
        get(urlEqualTo("/robots.txt"))
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "text/plain; charset=utf-8")
                    .withBody(body)));
  }

  /** A robots.txt that allows everything. */
  public static void stubAllowAllRobots(WireMockServer server) {
    stubRobots(server, "User-agent: *\nDisallow:\n");
  }

  /** A redirect with {@code Location: location}. */
  public static void stubRedirect(
      WireMockServer server, String pathAndQuery, int status, String location) {
    server.stubFor(
        get(urlEqualTo(pathAndQuery))
            .willReturn(aResponse().withStatus(status).withHeader("Location", location)));
  }

  /** An empty response with {@code status}. */
  public static void stubStatus(WireMockServer server, String pathAndQuery, int status) {
    server.stubFor(get(urlEqualTo(pathAndQuery)).willReturn(aResponse().withStatus(status)));
  }

  /** Every request the server received, oldest first. */
  public static List<LoggedRequest> requests(WireMockServer server) {
    return server.getAllServeEvents().reversed().stream().map(e -> e.getRequest()).toList();
  }
}
