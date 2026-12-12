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
 */
@ConfigurationProperties("tracker.web")
public record WebProperties(
    String username,
    String password,
    @DefaultValue("10") int maxFailedLogins,
    @DefaultValue("15m") Duration failedLoginWindow) {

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
