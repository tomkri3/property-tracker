package cz.propertytracker.web;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;

/**
 * Runs Flyway (the main migrations), then the test-only stub views {@value #STUB} in the same
 * database: P2-A's {@code v_property}, {@code v_interest_properties}, {@code listing.property_id}
 * and the columns it appends to {@code v_removed_listings}, with exactly the frozen columns. Also
 * registers {@value #FAKE_MCP_PATH}, a servlet of its own (not the {@code DispatcherServlet}) below
 * {@code /mcp}, like P2-D's MCP transport, to show that the token chain guards such a servlet.
 */
@TestConfiguration(proxyBeanMethods = false)
public class WebUiTestConfiguration {

  static final String STUB = "/web/stub-property-views.sql";

  /** v_bargain (phase 3) reads v_property: dropped before the stubs replace it, then recreated. */
  static final String BARGAIN_VIEW = "/db/migration/R__70_bargain.sql";

  /** A sub-path, so it never clashes with the real MCP servlet's own mapping after the merge. */
  public static final String FAKE_MCP_PATH = "/mcp/web-ui-test";

  @Bean
  ServletRegistrationBean<HttpServlet> fakeMcpServlet() {
    HttpServlet servlet =
        new HttpServlet() {
          @Override
          protected void service(HttpServletRequest request, HttpServletResponse response)
              throws IOException {
            response.setStatus(200);
            response.setContentType("text/plain");
            response.getWriter().write("fake mcp " + request.getMethod());
          }
        };
    ServletRegistrationBean<HttpServlet> registration =
        new ServletRegistrationBean<>(servlet, FAKE_MCP_PATH, FAKE_MCP_PATH + "/*");
    registration.setName("webUiTestFakeMcp");
    return registration;
  }

  @Bean
  FlywayMigrationStrategy migrateThenStubPropertyViews() {
    return flyway -> {
      flyway.migrate();
      try (Connection c = flyway.getConfiguration().getDataSource().getConnection();
          Statement st = c.createStatement()) {
        st.execute(script());
      } catch (Exception e) {
        throw new IllegalStateException("cannot apply " + STUB, e);
      }
    };
  }

  static String script() throws IOException {
    return "drop view if exists v_bargain;\n" + resource(STUB) + "\n" + resource(BARGAIN_VIEW);
  }

  private static String resource(String name) throws IOException {
    try (InputStream in = WebUiTestConfiguration.class.getResourceAsStream(name)) {
      if (in == null) {
        throw new IOException(name + " not found");
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
