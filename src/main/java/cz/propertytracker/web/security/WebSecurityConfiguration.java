package cz.propertytracker.web.security;

import cz.propertytracker.api.ApiTokenFilter;
import cz.propertytracker.web.WebProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.savedrequest.CookieRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.RequestHeaderRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Two filter chains (P2-C).
 *
 * <p>No anonymous request creates an HTTP session (P2-FIX-W): the saved request is kept in a cookie
 * ({@link CookieRequestCache}) and the CSRF token in a cookie ({@link CookieCsrfTokenRepository}),
 * so a client that never logs in costs the server no memory. A session exists only after a
 * successful login; it then lives {@link #LOGGED_IN_TIMEOUT} (an anonymous session would only get
 * the 30 minutes of {@code server.servlet.session.timeout}).
 *
 * <ol>
 *   <li><b>Token</b> ({@code /api/**}, {@code /mcp}, {@code /mcp/**}): stateless, no CSRF (a bearer
 *       token is no ambient credential), no session. {@link ApiTokenFilter} is the gate: without
 *       {@code Authorization: Bearer $TRACKER_API_TOKEN} ({@code /api/**}) or {@code
 *       $TRACKER_MCP_TOKEN} ({@code /mcp}, and only there) it answers 401 itself (also for unknown
 *       paths), so the chain then permits everything. A web session never opens the API. The filter
 *       is no longer registered with the servlet container on its own (it would also guard the web
 *       pages).
 *   <li><b>Web</b> (everything else): form login with the one user of {@code WEB_USERNAME} / {@code
 *       WEB_PASSWORD} (BCrypt in memory), session cookie (HttpOnly, SameSite=Lax: application.yml),
 *       CSRF on every form, {@code POST /logout}, a lockout after repeated failed logins per client
 *       address ({@link LoginAttemptLimiter}), a strict Content-Security-Policy. {@code
 *       /actuator/health}, the login page and static assets are open. An htmx request without a
 *       session gets 401 with {@code HX-Redirect: /login}.
 * </ol>
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class WebSecurityConfiguration {

  /** Paths of the token chain. */
  public static final String[] TOKEN_PATHS = {"/api/**", "/mcp", "/mcp/**"};

  /**
   * Same origin only, plus OpenStreetMap tiles for the map. No inline scripts or styles: the pages
   * load {@code /js/*.js} and {@code /css/app.css}.
   */
  public static final String CONTENT_SECURITY_POLICY =
      "default-src 'self'; script-src 'self'; style-src 'self'; "
          + "img-src 'self' data: https://tile.openstreetmap.org; connect-src 'self'; "
          + "font-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; "
          + "frame-ancestors 'none'";

  /**
   * Browsers may not use camera, microphone, location, payment, USB and the like on any page of
   * this app.
   */
  public static final String PERMISSIONS_POLICY =
      "accelerometer=(), autoplay=(), camera=(), display-capture=(), geolocation=(), gyroscope=(),"
          + " magnetometer=(), microphone=(), midi=(), payment=(), publickey-credentials-get=(),"
          + " usb=()";

  /** Lifetime of the session of a logged-in user (inactivity). */
  public static final Duration LOGGED_IN_TIMEOUT = Duration.ofHours(12);

  static final String LOGIN = "/login";

  /** Keeps the token filter out of the servlet container's own chain (it runs in chain 1). */
  @Bean
  FilterRegistrationBean<ApiTokenFilter> apiTokenFilterContainerRegistration(
      ApiTokenFilter filter) {
    FilterRegistrationBean<ApiTokenFilter> registration = new FilterRegistrationBean<>(filter);
    registration.setEnabled(false);
    return registration;
  }

  @Bean
  @Order(1)
  SecurityFilterChain tokenChain(HttpSecurity http, ApiTokenFilter tokenFilter) throws Exception {
    http.securityMatcher(TOKEN_PATHS)
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .requestCache(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .addFilterBefore(tokenFilter, AuthorizationFilter.class)
        .authorizeHttpRequests(a -> a.anyRequest().permitAll());
    return http.build();
  }

  @Bean
  @Order(2)
  SecurityFilterChain webChain(HttpSecurity http, LoginAttemptLimiter limiter) throws Exception {
    CookieRequestCache requestCache = new CookieRequestCache();
    // Only a GET page navigation is remembered: the browser's /favicon.ico and htmx requests would
    // otherwise replace the saved page, and the login would then redirect to them. (The custom
    // cache does not get Spring's default saved-request matcher, which skips them.)
    requestCache.setRequestMatcher(
        new AndRequestMatcher(
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/**"),
            new NegatedRequestMatcher(
                PathPatternRequestMatcher.withDefaults().matcher("/favicon.*")),
            new NegatedRequestMatcher(new RequestHeaderRequestMatcher("HX-Request", "true"))));
    CookieCsrfTokenRepository csrfTokens = new CookieCsrfTokenRepository();
    csrfTokens.setCookieCustomizer(c -> c.sameSite("Lax").httpOnly(true));
    http.requestCache(c -> c.requestCache(requestCache))
        .csrf(c -> c.csrfTokenRepository(csrfTokens))
        .authorizeHttpRequests(a ->
            a.requestMatchers("/actuator/health", "/actuator/health/**")
                .permitAll()
                .requestMatchers(LOGIN, "/error", "/favicon.ico", "/css/**", "/js/**", "/vendor/**")
                .permitAll()
                .anyRequest()
                .authenticated())
        .formLogin(f ->
            f.loginPage(LOGIN)
                .successHandler(new LockoutAwareSuccessHandler(limiter, requestCache))
                .failureHandler(new LockoutAwareFailureHandler(limiter)))
        .logout(l ->
            l.logoutUrl("/logout").logoutSuccessUrl(LOGIN + "?logout").deleteCookies("JSESSIONID"))
        .exceptionHandling(e -> e.authenticationEntryPoint(new HtmxAwareEntryPoint()))
        .addFilterBefore(new LockoutFilter(limiter), UsernamePasswordAuthenticationFilter.class)
        .headers(h ->
            h.contentSecurityPolicy(c -> c.policyDirectives(CONTENT_SECURITY_POLICY))
                .referrerPolicy(r -> r.policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                .permissionsPolicyHeader(p -> p.policy(PERMISSIONS_POLICY)));
    return http.build();
  }

  @Bean
  PasswordEncoder passwordEncoder() {
    return PasswordEncoderFactories.createDelegatingPasswordEncoder();
  }

  /** The one web user; {@link WebPasswordCheck} has already refused a weak password. */
  @Bean
  UserDetailsService webUser(WebProperties properties, PasswordEncoder encoder) {
    return new InMemoryUserDetailsManager(
        User.withUsername(properties.username().strip())
            .password(encoder.encode(properties.password().strip()))
            .roles("OWNER")
            .build());
  }

  /** The address the lockout counts: the TCP peer, never a forwarding header. */
  static String clientAddress(HttpServletRequest request) {
    String address = request.getRemoteAddr();
    return address == null ? "unknown" : address;
  }

  /** Refuses {@code POST /login} from a locked-out address before the password is checked. */
  static final class LockoutFilter extends OncePerRequestFilter {
    private final LoginAttemptLimiter limiter;
    private final RequestMatcher loginPost =
        PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, LOGIN);

    LockoutFilter(LoginAttemptLimiter limiter) {
      this.limiter = limiter;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
      if (loginPost.matches(request) && limiter.isLocked(clientAddress(request))) {
        response.sendRedirect(request.getContextPath() + LOGIN + "?locked");
        return;
      }
      chain.doFilter(request, response);
    }
  }

  /** Counts the failure; the attempt that reaches the limit already shows the lockout. */
  static final class LockoutAwareFailureHandler extends SimpleUrlAuthenticationFailureHandler {
    private final LoginAttemptLimiter limiter;

    LockoutAwareFailureHandler(LoginAttemptLimiter limiter) {
      super(LOGIN + "?error");
      this.limiter = limiter;
      // the default would store the exception in a new session: an anonymous client could open
      // one per failed login
      setAllowSessionCreation(false);
    }

    @Override
    public void onAuthenticationFailure(
        HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
        throws IOException, ServletException {
      if (limiter.recordFailure(clientAddress(request))) {
        getRedirectStrategy().sendRedirect(request, response, LOGIN + "?locked");
        return;
      }
      super.onAuthenticationFailure(request, response, e);
    }
  }

  /**
   * Clears the address's failures, sets the 12 h session timeout, then goes to the saved page or
   * {@code /}.
   */
  static final class LockoutAwareSuccessHandler
      extends SavedRequestAwareAuthenticationSuccessHandler {
    private final LoginAttemptLimiter limiter;

    LockoutAwareSuccessHandler(LoginAttemptLimiter limiter, CookieRequestCache requestCache) {
      this.limiter = limiter;
      setRequestCache(requestCache);
    }

    @Override
    public void onAuthenticationSuccess(
        HttpServletRequest request, HttpServletResponse response, Authentication authentication)
        throws ServletException, IOException {
      limiter.recordSuccess(clientAddress(request));
      // only a logged-in user's session lives long; the container default (30 min) is for the rest
      request.getSession().setMaxInactiveInterval((int) LOGGED_IN_TIMEOUT.toSeconds());
      super.onAuthenticationSuccess(request, response, authentication);
    }
  }

  /**
   * The login page for a browser; for an htmx request (whose answer would be swapped into a part of
   * the page) 401 with {@code HX-Redirect}, so htmx loads the login page as a whole.
   */
  static final class HtmxAwareEntryPoint implements AuthenticationEntryPoint {
    private final AuthenticationEntryPoint login = new LoginUrlAuthenticationEntryPoint(LOGIN);

    @Override
    public void commence(
        HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
        throws IOException, ServletException {
      if ("true".equals(request.getHeader("HX-Request"))) {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("HX-Redirect", request.getContextPath() + LOGIN);
        return;
      }
      login.commence(request, response, e);
    }
  }
}
