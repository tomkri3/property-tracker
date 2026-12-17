package cz.propertytracker.web.security;

import cz.propertytracker.config.StartupSecretsCheck;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Fails startup, before any bean is created, if the web UI login is not set up: {@code
 * WEB_USERNAME} blank or {@code change-me}, or {@code WEB_PASSWORD} blank, {@code change-me} or
 * shorter than {@code tracker.secrets.min-length} (16; the test profile lowers it), the same rule
 * as {@link StartupSecretsCheck}, or longer than {@value #MAX_BYTES} UTF-8 bytes (BCrypt ignores or
 * refuses the rest). Never logs a value.
 */
@Component
public final class WebPasswordCheck implements BeanFactoryPostProcessor, EnvironmentAware {

  static final String USERNAME_PROPERTY = "tracker.web.username";
  static final String PASSWORD_PROPERTY = "tracker.web.password";

  /** BCrypt's input limit. */
  static final int MAX_BYTES = 72;

  static final String MIN_LENGTH_PROPERTY = "tracker.secrets.min-length";

  private Environment environment;

  @Override
  public void setEnvironment(Environment environment) {
    this.environment = environment;
  }

  @Override
  public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
    Binder binder = Binder.get(environment);
    check(
        binder.bind(USERNAME_PROPERTY, String.class).orElse(null),
        binder.bind(PASSWORD_PROPERTY, String.class).orElse(null),
        binder.bind(MIN_LENGTH_PROPERTY, Integer.class).orElse(StartupSecretsCheck.MIN_LENGTH));
  }

  /**
   * Throws if the username is blank or {@code change-me}, or the password fails {@link
   * StartupSecretsCheck#requireSecret(String, String, String, int)}.
   *
   * @throws IllegalStateException naming the environment variable, never the value
   */
  static void check(String username, String password, int minLength) {
    String user = username == null ? "" : username.strip();
    if (user.isEmpty() || user.toLowerCase(Locale.ROOT).equals("change-me")) {
      throw new IllegalStateException(
          "WEB_USERNAME ("
              + USERNAME_PROPERTY
              + ") is "
              + (user.isEmpty() ? "blank" : "still 'change-me'")
              + ". Set the web UI user name in .env before starting.");
    }
    StartupSecretsCheck.requireSecret("WEB_PASSWORD", PASSWORD_PROPERTY, password, minLength);
    if (password.strip().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
      throw new IllegalStateException(
          "WEB_PASSWORD ("
              + PASSWORD_PROPERTY
              + ") is longer than "
              + MAX_BYTES
              + " bytes (UTF-8; accented characters count as 2-3). BCrypt cannot use more. Set a"
              + " shorter password in .env, e.g. 32 random characters.");
    }
  }
}
