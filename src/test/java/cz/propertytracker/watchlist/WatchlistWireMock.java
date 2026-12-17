package cz.propertytracker.watchlist;

import com.github.tomakehurst.wiremock.WireMockServer;
import cz.propertytracker.support.WireMockSupport;

/**
 * One WireMock server for the {@link WatchlistIntegrationTest} context, started on first use and
 * stopped when the test JVM exits. Tests call {@code resetAll()} before they stub.
 */
public final class WatchlistWireMock {

  private static WireMockServer server;

  private WatchlistWireMock() {}

  /** The started server. */
  public static synchronized WireMockServer server() {
    if (server == null) {
      WireMockServer s = WireMockSupport.start();
      Runtime.getRuntime().addShutdownHook(new Thread(s::stop, "watchlist-wiremock-stop"));
      server = s;
    }
    return server;
  }

  /** {@code http://localhost:<port>}. */
  public static String baseUrl() {
    return WireMockSupport.baseUrl(server());
  }
}
