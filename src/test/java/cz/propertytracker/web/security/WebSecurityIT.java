package cz.propertytracker.web.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cz.propertytracker.web.WebUiTest;
import cz.propertytracker.web.WebUiTestConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * The two filter chains: pages need the form login (CSRF, lockout, logout, session cookie), the API
 * keeps its bearer token and never takes a web session, health and static assets are open.
 */
@WebUiTest
class WebSecurityIT {

  static final String USER = "test-user";
  static final String PASSWORD = "test-web-password";
  static final String TOKEN = "test-api-token";
  static final String MCP_TOKEN = "test-mcp-token";

  @Autowired MockMvc mvc;
  @Autowired LoginAttemptLimiter limiter;
  @Autowired JdbcClient jdbc;
  @Autowired org.springframework.boot.web.server.autoconfigure.ServerProperties serverProperties;
  @LocalServerPort int port;

  @AfterEach
  void forgetFailedLogins() {
    limiter.clear();
  }

  static RequestPostProcessor from(String address) {
    return request -> {
      request.setRemoteAddr(address);
      return request;
    };
  }

  MvcResult login(String address, String password) throws Exception {
    return mvc.perform(
            post("/login")
                .param("username", USER)
                .param("password", password)
                .with(csrf())
                .with(from(address)))
        .andReturn();
  }

  @Test
  void everyPageNeedsALogin() throws Exception {
    for (String page : List.of("/", "/watchlist", "/removed", "/property/1", "/nowhere")) {
      mvc.perform(get(page)).andExpect(status().isFound()).andExpect(redirectedUrl("/login"));
    }
    mvc.perform(post("/watchlist").param("url", "https://example.com/").with(csrf()))
        .andExpect(status().isFound())
        .andExpect(redirectedUrl("/login"));
  }

  @Test
  void anHtmxRequestWithoutASessionIsToldToLoadTheLoginPage() throws Exception {
    mvc.perform(get("/").header("HX-Request", "true"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("HX-Redirect", "/login"));
  }

  @Test
  void theLoginPageHealthAndAssetsAreOpen() throws Exception {
    mvc.perform(get("/login"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"_csrf\"")));
    mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    mvc.perform(get("/css/app.css")).andExpect(status().isOk());
    mvc.perform(get("/js/property-map.js")).andExpect(status().isOk());
    mvc.perform(get("/vendor/htmx-2.0.11/htmx.min.js")).andExpect(status().isOk());
    mvc.perform(get("/vendor/leaflet-1.9.4/leaflet.js")).andExpect(status().isOk());
  }

  @Test
  void theConfiguredUserLogsIn() throws Exception {
    MvcResult r = login("203.0.113.11", PASSWORD);
    assertThat(r.getResponse().getStatus()).isEqualTo(302);
    assertThat(r.getResponse().getRedirectedUrl()).isEqualTo("/");
    mvc.perform(get("/").session((MockHttpSession) r.getRequest().getSession()))
        .andExpect(status().isOk())
        .andExpect(authenticated().withUsername(USER));
  }

  @Test
  void aWrongPasswordOrUserIsRefused() throws Exception {
    mvc.perform(
            post("/login")
                .param("username", USER)
                .param("password", "wrong")
                .with(csrf())
                .with(from("203.0.113.12")))
        .andExpect(redirectedUrl("/login?error"))
        .andExpect(unauthenticated());
    mvc.perform(
            post("/login")
                .param("username", "someone")
                .param("password", PASSWORD)
                .with(csrf())
                .with(from("203.0.113.12")))
        .andExpect(redirectedUrl("/login?error"))
        .andExpect(unauthenticated());
  }

  @Test
  void aLoginWithoutTheCsrfTokenIsRefused() throws Exception {
    mvc.perform(post("/login").param("username", USER).param("password", PASSWORD))
        .andExpect(status().isForbidden())
        .andExpect(unauthenticated());
  }

  @Test
  void tenFailedLoginsLockTheAddressEvenForTheRightPassword() throws Exception {
    for (int i = 1; i <= 9; i++) {
      assertThat(login("203.0.113.21", "wrong-" + i).getResponse().getRedirectedUrl())
          .isEqualTo("/login?error");
    }
    assertThat(login("203.0.113.21", "wrong-10").getResponse().getRedirectedUrl())
        .isEqualTo("/login?locked");

    MvcResult locked = login("203.0.113.21", PASSWORD);
    assertThat(locked.getResponse().getRedirectedUrl()).isEqualTo("/login?locked");
    mvc.perform(get("/").session((MockHttpSession) locked.getRequest().getSession()))
        .andExpect(status().isFound());

    // another address is not affected
    assertThat(login("203.0.113.22", PASSWORD).getResponse().getRedirectedUrl()).isEqualTo("/");
    mvc.perform(get("/login").param("locked", ""))
        .andExpect(
            content().string(org.hamcrest.Matchers.containsString("Too many failed logins")));
  }

  @Test
  void logoutNeedsAPostWithTheCsrfToken() throws Exception {
    MvcResult r = login("203.0.113.31", PASSWORD);
    MockHttpSession session = (MockHttpSession) r.getRequest().getSession();
    mvc.perform(post("/logout").session(session)).andExpect(status().isForbidden());
    mvc.perform(post("/logout").session(session).with(csrf()))
        .andExpect(redirectedUrl("/login?logout"));
    assertThat(session.isInvalid()).isTrue();
  }

  @Test
  void everyFormNeedsTheCsrfToken() throws Exception {
    long before = jdbc.sql("select count(*) from watchlist").query(Long.class).single();
    for (String form :
        List.of(
            "/watchlist",
            "/watchlist/1/note",
            "/watchlist/1/remove",
            "/property/1/watch",
            "/property/1/unwatch")) {
      mvc.perform(post(form).param("url", "https://example.com/").with(user(USER)))
          .andExpect(status().isForbidden());
    }
    assertThat(jdbc.sql("select count(*) from watchlist").query(Long.class).single())
        .isEqualTo(before);
  }

  @Test
  void theApiKeepsItsBearerTokenAndIgnoresTheWebSession() throws Exception {
    mvc.perform(get("/api/watchlist"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("WWW-Authenticate", "Bearer"))
        .andExpect(content().json("{\"status\":401,\"error\":\"unauthorized\"}"));
    mvc.perform(get("/api/watchlist").with(user(USER))).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/nothing-here")).andExpect(status().isUnauthorized());
    mvc.perform(get("/mcp")).andExpect(status().isUnauthorized());
    mvc.perform(post("/mcp/anything")).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/watchlist").header("Authorization", "Bearer " + TOKEN))
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist("Set-Cookie"));
    // the MCP token is valid on /mcp only
    mvc.perform(get("/api/watchlist").header("Authorization", "Bearer " + MCP_TOKEN))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/api/admin/crawl").header("Authorization", "Bearer " + MCP_TOKEN))
        .andExpect(status().isUnauthorized());
  }

  /**
   * {@code /mcp} is P2-D's MCP transport, a servlet of its own: without the token 401 from {@code
   * ApiTokenFilter} (never a redirect to the login page), with it no CSRF refusal and no session.
   * Real HTTP, because MockMvc only runs the {@code DispatcherServlet}.
   */
  @Test
  void mcpNeedsTheTokenButNoCsrfTokenAndNeverRedirectsToTheLogin() throws Exception {
    for (String path : List.of("/mcp", WebUiTestConfiguration.FAKE_MCP_PATH)) {
      HttpResponse<String> anonymous = http("POST", path, null);
      assertThat(anonymous.statusCode()).as(path).isEqualTo(401);
      assertThat(anonymous.body()).isEqualTo("{\"status\":401,\"error\":\"unauthorized\"}");
      assertThat(anonymous.headers().firstValue("Location")).isEmpty();
      assertThat(http("POST", path, "wrong-token").statusCode()).isEqualTo(401);
      assertThat(http("GET", path, null).statusCode()).isEqualTo(401);
      // the API token is no key to /mcp (and the MCP token none to /api: next test)
      assertThat(http("POST", path, TOKEN).statusCode()).as(path).isEqualTo(401);

      HttpResponse<String> withToken = http("POST", path, MCP_TOKEN);
      // the real MCP servlet answers after the merge; here /mcp itself has no handler (404)
      assertThat(withToken.statusCode()).as(path).isNotIn(401, 403, 302);
      assertThat(withToken.headers().allValues("Set-Cookie")).isEmpty();
    }
    HttpResponse<String> fake = http("POST", WebUiTestConfiguration.FAKE_MCP_PATH, MCP_TOKEN);
    assertThat(fake.statusCode()).isEqualTo(200);
    assertThat(fake.body()).isEqualTo("fake mcp POST");
  }

  HttpResponse<String> http(String method, String path, String token) throws Exception {
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .method(method, HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\"}"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream");
    if (token != null) {
      b.header("Authorization", "Bearer " + token);
    }
    return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void theApiTakesNoCsrfTokenAndCreatesNoSession() throws Exception {
    MvcResult r =
        mvc.perform(
                post("/api/watchlist")
                    .header("Authorization", "Bearer " + TOKEN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"url\":\"https://example.com/listing/1\"}"))
            .andExpect(status().isUnprocessableContent())
            .andReturn();
    assertThat(r.getRequest().getSession(false)).isNull();
  }

  @Test
  void pagesSendAStrictContentSecurityPolicy() throws Exception {
    mvc.perform(get("/login"))
        .andExpect(
            header()
                .string(
                    "Content-Security-Policy", WebSecurityConfiguration.CONTENT_SECURITY_POLICY))
        .andExpect(header().string("X-Frame-Options", "DENY"))
        .andExpect(header().string("X-Content-Type-Options", "nosniff"))
        .andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"));
    assertThat(WebSecurityConfiguration.CONTENT_SECURITY_POLICY)
        .contains("script-src 'self';")
        .doesNotContain("unsafe-inline")
        .doesNotContain("unsafe-eval");
  }

  @Test
  void aLoggedInSessionLastsTwelveHoursAnyOtherThirtyMinutes() throws Exception {
    MvcResult r = login("203.0.113.41", PASSWORD);
    assertThat(r.getResponse().getStatus()).isEqualTo(302);
    assertThat(r.getRequest().getSession(false).getMaxInactiveInterval()).isEqualTo(12 * 60 * 60);
    assertThat(serverProperties.getServlet().getSession().getTimeout())
        .isEqualTo(java.time.Duration.ofMinutes(30));
  }

  @Test
  void pagesSendAPermissionsPolicyThatSwitchesTheDeviceFeaturesOff() throws Exception {
    mvc.perform(get("/login"))
        .andExpect(
            header().string("Permissions-Policy", WebSecurityConfiguration.PERMISSIONS_POLICY));
    assertThat(WebSecurityConfiguration.PERMISSIONS_POLICY)
        .contains("camera=()", "microphone=()", "geolocation=()", "payment=()", "usb=()");
  }

  @Test
  void htmxIsToldNotToRunScriptTagsInSwappedContent() throws Exception {
    mvc.perform(get("/login"))
        .andExpect(
            content().string(org.hamcrest.Matchers.containsString("\"allowScriptTags\": false")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("\"allowEval\": false")));
  }
}
