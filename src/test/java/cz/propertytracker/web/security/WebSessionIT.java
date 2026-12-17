package cz.propertytracker.web.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import cz.propertytracker.web.WebUiTest;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * No anonymous request opens an HTTP session (P2-FIX-W): a client that never logs in costs the
 * server no memory. CSRF (a cookie token), login, the saved request (a cookie) and logout still
 * work, over real HTTP.
 *
 * <p>An application context of its own (the property below differs from every other test's): Spring
 * Security's MockMvc {@code csrf()} post-processor swaps the token repository of the shared {@code
 * CsrfFilter}, so the cookie repository of the real configuration is only seen in a context that no
 * such test has touched. This class therefore uses no {@code csrf()}.
 */
@WebUiTest
@TestPropertySource(properties = "tracker.web.failed-login-window=16m")
class WebSessionIT {

  static final String USER = "test-user";
  static final String PASSWORD = "test-web-password";

  @Autowired MockMvc mvc;
  @Autowired LoginAttemptLimiter limiter;
  @LocalServerPort int port;

  @AfterEach
  void forgetFailedLogins() {
    limiter.clear();
  }

  /** A real-HTTP client that keeps cookies by hand, never follows a redirect. */
  final class Browser {
    final HttpClient client =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    final Map<String, String> cookies = new LinkedHashMap<>();
    final List<String> setCookies = new ArrayList<>();

    HttpResponse<String> send(
        String method, String path, Map<String, String> form, String... headers) throws Exception {
      HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
      if (form == null) {
        b.method(method, HttpRequest.BodyPublishers.noBody());
      } else {
        StringBuilder body = new StringBuilder();
        form.forEach((k, v) ->
            body.append(body.isEmpty() ? "" : "&")
                .append(URLEncoder.encode(k, StandardCharsets.UTF_8))
                .append('=')
                .append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
        b.method(method, HttpRequest.BodyPublishers.ofString(body.toString()))
            .header("Content-Type", "application/x-www-form-urlencoded");
      }
      if (!cookies.isEmpty()) {
        b.header(
            "Cookie",
            String.join(
                "; ",
                cookies.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList()));
      }
      for (int i = 0; i < headers.length; i += 2) {
        b.header(headers[i], headers[i + 1]);
      }
      HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
      for (String c : r.headers().allValues("Set-Cookie")) {
        setCookies.add(c);
        String pair = c.split(";", 2)[0];
        String name = pair.substring(0, pair.indexOf('='));
        String value = pair.substring(pair.indexOf('=') + 1);
        if (value.isEmpty() || c.contains("Max-Age=0")) {
          cookies.remove(name);
        } else {
          cookies.put(name, value);
        }
      }
      return r;
    }

    String csrfFromLoginPage() throws Exception {
      HttpResponse<String> page = send("GET", "/login", null);
      Matcher m = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
      assertThat(m.find()).as(page.body()).isTrue();
      return m.group(1);
    }

    boolean hasSessionCookie() {
      return setCookies.stream().anyMatch(c -> c.startsWith("JSESSIONID="));
    }
  }

  @Test
  void anonymousRequestsCreateNoSession() throws Exception {
    Browser anonymous = new Browser();
    for (String path :
        List.of("/login", "/", "/watchlist", "/removed", "/property/1", "/nowhere")) {
      anonymous.send("GET", path, null, "X-Padding", "x".repeat(6000));
    }
    anonymous.send("GET", "/?n=1&q=" + "y".repeat(3000), null);
    anonymous.send("POST", "/login", Map.of("username", USER, "password", "wrong"));
    // a wrong password with a valid CSRF token (anyone can get one) must not open a session either
    String csrf = anonymous.csrfFromLoginPage();
    for (int i = 0; i < 3; i++) {
      HttpResponse<String> refused =
          anonymous.send(
              "POST", "/login", Map.of("username", USER, "password", "wrong-" + i, "_csrf", csrf));
      assertThat(refused.headers().firstValue("Location"))
          .hasValueSatisfying(l -> assertThat(l).endsWith("/login?error"));
    }
    anonymous.send("POST", "/watchlist", Map.of("url", "https://example.com/"));
    anonymous.send("GET", "/watchlist", null, "HX-Request", "true");
    anonymous.send("GET", "/api/watchlist", null);
    anonymous.send("GET", "/mcp", null);
    assertThat(anonymous.setCookies).noneMatch(c -> c.startsWith("JSESSIONID="));
    assertThat(anonymous.hasSessionCookie()).isFalse();

    // MockMvc: the session is not even created inside the container
    for (String page : List.of("/", "/watchlist", "/removed", "/login", "/nowhere")) {
      MvcResult r = mvc.perform(get(page)).andReturn();
      assertThat(r.getRequest().getSession(false)).as(page).isNull();
      assertThat(r.getResponse().getHeaders("Set-Cookie"))
          .as(page)
          .noneMatch(c -> c.startsWith("JSESSIONID="));
    }
  }

  @Test
  void loginCsrfAndLogoutStillWorkWithoutAnAnonymousSession() throws Exception {
    Browser b = new Browser();
    String csrf = b.csrfFromLoginPage();
    assertThat(b.hasSessionCookie()).isFalse();
    assertThat(b.cookies).containsKey("XSRF-TOKEN");
    assertThat(b.setCookies)
        .filteredOn(c -> c.startsWith("XSRF-TOKEN="))
        .allSatisfy(c -> assertThat(c).contains("HttpOnly").containsIgnoringCase("SameSite=Lax"));

    // a missing or a wrong token is refused
    Map<String, String> credentials = Map.of("username", USER, "password", PASSWORD);
    assertThat(b.send("POST", "/login", credentials).statusCode()).isEqualTo(403);
    Map<String, String> wrong = new LinkedHashMap<>(credentials);
    wrong.put("_csrf", "forged-" + csrf);
    assertThat(b.send("POST", "/login", wrong).statusCode()).isEqualTo(403);
    // the token of another browser is no use either
    Map<String, String> foreign = new LinkedHashMap<>(credentials);
    foreign.put("_csrf", new Browser().csrfFromLoginPage());
    assertThat(b.send("POST", "/login", foreign).statusCode()).isEqualTo(403);
    assertThat(b.hasSessionCookie()).isFalse();

    // the right token logs in; only now there is a session, with the cookie flags
    Map<String, String> good = new LinkedHashMap<>(credentials);
    good.put("_csrf", csrf);
    HttpResponse<String> login = b.send("POST", "/login", good);
    assertThat(login.statusCode()).isEqualTo(302);
    assertThat(login.headers().firstValue("Location"))
        .hasValueSatisfying(l -> assertThat(l).endsWith("/"));
    String session =
        b.setCookies.stream().filter(c -> c.startsWith("JSESSIONID=")).findFirst().orElseThrow();
    assertThat(session).contains("HttpOnly").containsIgnoringCase("SameSite=Lax");
    assertThat(b.send("GET", "/", null).statusCode()).isEqualTo(200);
    assertThat(b.send("GET", "/watchlist", null).statusCode()).isEqualTo(200);

    // a form post of the logged-in user needs the CSRF token too
    assertThat(b.send("POST", "/watchlist/1/remove", Map.of()).statusCode()).isEqualTo(403);
    assertThat(b.send("POST", "/logout", Map.of()).statusCode()).isEqualTo(403);
    assertThat(b.send("GET", "/", null).statusCode()).isEqualTo(200);

    // logout (POST with the token) ends the session
    String pageToken = csrfFromPage(b);
    HttpResponse<String> logout = b.send("POST", "/logout", Map.of("_csrf", pageToken));
    assertThat(logout.statusCode()).isEqualTo(302);
    assertThat(logout.headers().firstValue("Location"))
        .hasValueSatisfying(l -> assertThat(l).endsWith("/login?logout"));
    assertThat(b.send("GET", "/", null).statusCode()).isEqualTo(302);
  }

  String csrfFromPage(Browser b) throws Exception {
    HttpResponse<String> page = b.send("GET", "/watchlist", null);
    Matcher m = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
    assertThat(m.find()).isTrue();
    return m.group(1);
  }

  @Test
  void theSavedRequestSurvivesTheLoginWithoutASession() throws Exception {
    Browser b = new Browser();
    HttpResponse<String> redirect = b.send("GET", "/watchlist", null);
    assertThat(redirect.statusCode()).isEqualTo(302);
    assertThat(b.hasSessionCookie()).isFalse();
    assertThat(b.cookies).containsKey("REDIRECT_URI");

    Map<String, String> form = new LinkedHashMap<>();
    form.put("username", USER);
    form.put("password", PASSWORD);
    form.put("_csrf", b.csrfFromLoginPage());
    HttpResponse<String> login = b.send("POST", "/login", form);
    assertThat(login.statusCode()).isEqualTo(302);
    assertThat(login.headers().firstValue("Location"))
        .hasValueSatisfying(l -> assertThat(l).endsWith("/watchlist"));
  }

  @Test
  void aFaviconRequestDoesNotReplaceTheSavedRequest() throws Exception {
    Browser b = new Browser();
    assertThat(b.send("GET", "/", null).statusCode()).isEqualTo(302);
    assertThat(b.cookies).containsKey("REDIRECT_URI");

    // the browser asks for the icon while the login page loads: no redirect to the login page,
    // and the saved request stays "/"
    HttpResponse<String> favicon = b.send("GET", "/favicon.ico", null);
    assertThat(favicon.statusCode()).isNotEqualTo(302);
    assertThat(favicon.headers().firstValue("Location").orElse("")).doesNotContain("/login");
    assertThat(favicon.headers().allValues("Set-Cookie"))
        .noneMatch(c -> c.startsWith("REDIRECT_URI="));

    Map<String, String> form = new LinkedHashMap<>();
    form.put("username", USER);
    form.put("password", PASSWORD);
    form.put("_csrf", b.csrfFromLoginPage());
    HttpResponse<String> login = b.send("POST", "/login", form);
    assertThat(login.statusCode()).isEqualTo(302);
    assertThat(login.headers().firstValue("Location"))
        .hasValueSatisfying(l -> assertThat(l).endsWith("/"));
  }
}
