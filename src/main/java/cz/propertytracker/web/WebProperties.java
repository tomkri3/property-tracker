package cz.propertytracker.web;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The web UI's login ({@code tracker.web}, P2-C). One user from the environment; {@link
 * cz.propertytracker.web.security.WebPasswordCheck} refuses a weak password at startup.
 *
 * @param username {@code WEB_USERNAME}
 * @param password {@code WEB_PASSWORD}
 * @param maxFailedLogins failed logins from one address within {@code failedLoginWindow} after
 *     which that address may not log in until the window has passed
 * @param failedLoginWindow the lockout window
 * @param metabaseUrl {@code METABASE_URL}: an http(s) URL; the navigation links to it, empty = no
 *     link
 */
@ConfigurationProperties("tracker.web")
public record WebProperties(
    String username,
    String password,
    @DefaultValue("10") int maxFailedLogins,
    @DefaultValue("15m") Duration failedLoginWindow,
    @DefaultValue("") String metabaseUrl) {

  public WebProperties {
    metabaseUrl = metabaseUrl == null ? "" : metabaseUrl.strip();
    if (!metabaseUrl.isEmpty()) {
      try {
        java.net.URI u = new java.net.URI(metabaseUrl);
        String scheme = u.getScheme();
        if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
            || u.getRawAuthority() == null
            || u.getRawAuthority().isBlank()) {
          throw new IllegalStateException("METABASE_URL must be an http(s) URL or empty");
        }
      } catch (java.net.URISyntaxException e) {
        throw new IllegalStateException("METABASE_URL must be an http(s) URL or empty", e);
      }
    }
  }

  /** Never prints the password. */
  @Override
  public String toString() {
    return "WebProperties[username="
        + username
        + ", maxFailedLogins="
        + maxFailedLogins
        + ", failedLoginWindow="
        + failedLoginWindow
        + "]";
  }
}
