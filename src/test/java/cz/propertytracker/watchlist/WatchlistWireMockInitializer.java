package cz.propertytracker.watchlist;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Sets {@code test.base-url} to the shared {@link WatchlistWireMock} server before the context
 * refreshes. (A {@code DynamicPropertyRegistrar} bean would come too late: the web server, and with
 * it {@code TrackerProperties}, is created before such beans run.)
 */
public class WatchlistWireMockInitializer
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    TestPropertyValues.of("test.base-url=" + WatchlistWireMock.baseUrl()).applyTo(context);
  }
}
