package cz.propertytracker.mcp;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code tracker.mcp.*} (yml only, no environment key).
 *
 * @param allowedOrigins browser origins allowed to call {@code /mcp} ({@code
 *     http://localhost:6274}, a port wildcard {@code http://localhost:*} works too). A request with
 *     an {@code Origin} header that is not listed is refused with 403 (DNS-rebinding guard of the
 *     MCP transport spec); requests without {@code Origin} (Claude Code, other non-browser clients)
 *     are not affected. Default: none.
 * @param token bearer token of {@code /mcp}, valid only there ({@code TRACKER_MCP_TOKEN}); {@link
 *     McpTokenCheck} refuses a blank, placeholder, short or API-token-equal value at startup
 */
@ConfigurationProperties("tracker.mcp")
public record McpProperties(List<String> allowedOrigins, String token) {

  /** Never prints the token. */
  @Override
  public String toString() {
    return "McpProperties[allowedOrigins=" + allowedOrigins + "]";
  }

  public McpProperties {
    allowedOrigins =
        allowedOrigins == null
            ? List.of()
            : allowedOrigins.stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
  }
}
