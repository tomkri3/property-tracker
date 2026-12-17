package cz.propertytracker.api;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.mcp.McpProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Requires a bearer token on every request except the health endpoint ({@code /actuator/health} and
 * its sub-paths): {@code Authorization: Bearer <TRACKER_MCP_TOKEN>} on {@code /mcp} and {@code
 * /mcp/**}, and only there; {@code Bearer <TRACKER_API_TOKEN>} everywhere else ({@code /api/**}).
 * Neither token opens the other's paths: the MCP client (an LLM agent that reads seller-written
 * text) never holds the admin token. {@code /api/**} is always protected, also for paths that do
 * not exist (401, not 404). Fails closed on odd paths.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiTokenFilter extends OncePerRequestFilter {

  private static final String HEALTH = "/actuator/health";
  private static final String BEARER = "bearer ";

  private static final String MCP = "/mcp";

  private final byte[] apiToken;
  private final byte[] mcpToken;

  public ApiTokenFilter(TrackerProperties properties, McpProperties mcp) {
    this.apiToken = token(properties.api() == null ? null : properties.api().token(), "api");
    this.mcpToken = token(mcp == null ? null : mcp.token(), "mcp");
  }

  private static byte[] token(String token, String name) {
    if (token == null || token.isBlank()) {
      throw new IllegalStateException(
          "tracker."
              + name
              + ".token (TRACKER_"
              + name.toUpperCase(Locale.ROOT)
              + "_TOKEN) is not set");
    }
    return token.strip().getBytes(StandardCharsets.UTF_8);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (isPublic(request) || hasValidToken(request)) {
      chain.doFilter(request, response);
      return;
    }
    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    response.setHeader("WWW-Authenticate", "Bearer");
    response.setContentType("application/json");
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.getWriter().write("{\"status\":401,\"error\":\"unauthorized\"}");
  }

  /** Only the health endpoint is public; any path that is not plain ASCII segments is not. */
  static boolean isPublic(HttpServletRequest request) {
    String uri = request.getRequestURI();
    String context = request.getContextPath();
    if (uri == null || (context != null && !uri.startsWith(context))) {
      return false;
    }
    String path = context == null ? uri : uri.substring(context.length());
    if (path.contains("..")
        || path.contains("//")
        || path.contains(";")
        || path.contains("%")
        || path.contains("\\")) {
      return false;
    }
    return path.equals(HEALTH) || path.startsWith(HEALTH + "/");
  }

  /** The request path without the context path, or null if it is odd (never authorised). */
  static String plainPath(HttpServletRequest request) {
    String uri = request.getRequestURI();
    String context = request.getContextPath();
    if (uri == null || (context != null && !uri.startsWith(context))) {
      return null;
    }
    String path = context == null ? uri : uri.substring(context.length());
    if (path.contains("..")
        || path.contains("//")
        || path.contains(";")
        || path.contains("%")
        || path.contains("\\")) {
      return null;
    }
    return path;
  }

  private boolean hasValidToken(HttpServletRequest request) {
    String path = plainPath(request);
    if (path == null) {
      return false;
    }
    byte[] expected = path.equals(MCP) || path.startsWith(MCP + "/") ? mcpToken : apiToken;
    String header = request.getHeader("Authorization");
    if (header == null || header.length() <= BEARER.length()) {
      return false;
    }
    if (!header.substring(0, BEARER.length()).toLowerCase(Locale.ROOT).equals(BEARER)) {
      return false;
    }
    byte[] provided = header.substring(BEARER.length()).strip().getBytes(StandardCharsets.UTF_8);
    return MessageDigest.isEqual(expected, provided);
  }
}
