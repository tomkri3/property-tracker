package cz.propertytracker.web;

import com.github.tomakehurst.wiremock.WireMockServer;
import cz.propertytracker.support.PostgisContainer;
import cz.propertytracker.support.WireMockSupport;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The web UI tests' own database {@value #DB} in the shared PostGIS container (created once per
 * test JVM), so the stub views of {@code web/stub-property-views.sql} never reach another package's
 * tests; and one WireMock server that every source's base URL points at ({@code test.base-url}), so
 * a watchlist add reads a stubbed page and nothing leaves localhost.
 */
public class WebUiTestDatabase
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  static final String DB = "web_ui";

  private static String url;
  private static WireMockServer wireMock;

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    PostgreSQLContainer c = PostgisContainer.get();
    TestPropertyValues.of(
            "spring.datasource.url=" + url(),
            "spring.datasource.username=" + c.getUsername(),
            "spring.datasource.password=" + c.getPassword(),
            "test.base-url=" + WireMockSupport.baseUrl(wireMock()))
        .applyTo(context);
  }

  /** The JDBC URL of {@value #DB}, created on first use. */
  static synchronized String url() {
    if (url == null) {
      PostgreSQLContainer c = PostgisContainer.get();
      try (Connection admin =
              DriverManager.getConnection(c.getJdbcUrl(), c.getUsername(), c.getPassword());
          Statement st = admin.createStatement()) {
        st.execute("drop database if exists " + DB);
        st.execute("create database " + DB);
      } catch (Exception e) {
        throw new IllegalStateException("cannot create the web UI test database", e);
      }
      url = c.getJdbcUrl().replace("/" + c.getDatabaseName(), "/" + DB);
    }
    return url;
  }

  /** The shared WireMock server, started on first use, stopped when the JVM exits. */
  static synchronized WireMockServer wireMock() {
    if (wireMock == null) {
      WireMockServer s = WireMockSupport.start();
      Runtime.getRuntime().addShutdownHook(new Thread(s::stop, "web-ui-wiremock-stop"));
      wireMock = s;
    }
    return wireMock;
  }
}
