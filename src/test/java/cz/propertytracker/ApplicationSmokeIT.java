package cz.propertytracker;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.support.PostgisTestConfiguration;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/** The whole application starts on PostGIS; health is open, everything else needs the token. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(PostgisTestConfiguration.class)
class ApplicationSmokeIT {

  private static final HttpClient HTTP = HttpClient.newHttpClient();

  @LocalServerPort int port;
  @Autowired TrackerProperties properties;

  @Test
  void healthIsUpWithoutToken() throws Exception {
    HttpResponse<String> response = get("/actuator/health", null);
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
  }

  @Test
  void apiNeedsTheToken() throws Exception {
    assertThat(get("/api/admin/runs", null).statusCode()).isEqualTo(401);
    assertThat(get("/api/admin/runs", "wrong-token").statusCode()).isEqualTo(401);
    assertThat(get("/api/admin/runs", "test-api-token").statusCode()).isEqualTo(200);
  }

  @Test
  void healthPrefixCannotBeUsedToReachTheApi() throws Exception {
    assertThat(get("/actuator/health/../../api/admin/runs", null).statusCode()).isIn(400, 401);
    assertThat(get("/actuator/health;x=1/../../api/admin/runs", null).statusCode()).isIn(400, 401);
  }

  @Test
  void testProfileIsBound() {
    assertThat(properties.crawl().scheduleEnabled()).isFalse();
    assertThat(properties.http().allowedHosts()).containsExactly("localhost");
    assertThat(properties.sources())
        .containsOnlyKeys("idnes", "bezrealitky", "remax", "bazos", "sreality");
    assertThat(properties.source("idnes").baseUrl()).hasHost("localhost");
    assertThat(properties.source("sreality").enabled()).isFalse();
  }

  private HttpResponse<String> get(String path, String token)
      throws IOException, InterruptedException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
