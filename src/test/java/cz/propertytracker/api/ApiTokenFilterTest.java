package cz.propertytracker.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.mcp.McpProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ApiTokenFilterTest {

  private final ApiTokenFilter filter =
      new ApiTokenFilter(properties("s3cret-token"), mcp("mcp-s3cret-token"));

  @Test
  void healthIsPublic() throws Exception {
    assertThat(status("/actuator/health", null)).isEqualTo(200);
    assertThat(status("/actuator/health/liveness", null)).isEqualTo(200);
  }

  @Test
  void everythingElseNeedsTheToken() throws Exception {
    assertThat(status("/api/watchlist", null)).isEqualTo(401);
    assertThat(status("/api/watchlist", "Bearer wrong")).isEqualTo(401);
    assertThat(status("/api/watchlist", "Basic s3cret-token")).isEqualTo(401);
    assertThat(status("/api/watchlist", "Bearer ")).isEqualTo(401);
    assertThat(status("/", null)).isEqualTo(401);
    assertThat(status("/actuator/healthz", null)).isEqualTo(401);
  }

  @Test
  void validTokenPasses() throws Exception {
    assertThat(status("/api/watchlist", "Bearer s3cret-token")).isEqualTo(200);
    assertThat(status("/api/watchlist", "bearer s3cret-token")).isEqualTo(200);
  }

  @Test
  void oddPathsUnderHealthAreNotPublic() throws Exception {
    assertThat(status("/actuator/health/../../api/x", null)).isEqualTo(401);
    assertThat(status("/actuator/health;a=b", null)).isEqualTo(401);
    assertThat(status("/actuator/health/%2e%2e/api", null)).isEqualTo(401);
    assertThat(status("/actuator/health//x", null)).isEqualTo(401);
  }

  @Test
  void blankTokenIsRejectedAtConstruction() {
    assertThatThrownBy(() -> new ApiTokenFilter(properties(" "), mcp("mcp-s3cret-token")))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void blankMcpTokenIsRejectedAtConstruction() {
    assertThatThrownBy(() -> new ApiTokenFilter(properties("s3cret-token"), mcp(" ")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("MCP");
  }

  @Test
  void theMcpTokenOpensOnlyMcp() throws Exception {
    assertThat(status("/mcp", "Bearer mcp-s3cret-token")).isEqualTo(200);
    assertThat(status("/mcp/anything", "Bearer mcp-s3cret-token")).isEqualTo(200);
    assertThat(status("/api/watchlist", "Bearer mcp-s3cret-token")).isEqualTo(401);
    assertThat(status("/api/admin/crawl", "Bearer mcp-s3cret-token")).isEqualTo(401);
  }

  @Test
  void theApiTokenDoesNotOpenMcp() throws Exception {
    assertThat(status("/mcp", "Bearer s3cret-token")).isEqualTo(401);
    assertThat(status("/mcp/anything", "Bearer s3cret-token")).isEqualTo(401);
    assertThat(status("/mcp", null)).isEqualTo(401);
  }

  @Test
  void aPathThatNormalisesToMcpNeverTakesTheApiToken() throws Exception {
    for (String path :
        new String[] {"/api/../mcp", "/api/..;/mcp", "/api/%2e%2e/mcp", "/api//../mcp"}) {
      assertThat(status(path, "Bearer s3cret-token")).as(path).isEqualTo(401);
      assertThat(status(path, "Bearer mcp-s3cret-token")).as(path).isEqualTo(401);
    }
  }

  private static McpProperties mcp(String token) {
    return new McpProperties(java.util.List.of(), token);
  }

  private int status(String uri, String authorization) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
    if (authorization != null) {
      request.addHeader("Authorization", authorization);
    }
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    return response.getStatus();
  }

  private static TrackerProperties properties(String token) {
    return new TrackerProperties(
        new TrackerProperties.Api(token), "salt", null, null, java.util.Map.of(), null, null);
  }
}
