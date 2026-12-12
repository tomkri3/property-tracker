package cz.propertytracker.config;

import java.util.Locale;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Fails startup, before any bean touches the database or the network, if a secret the application
 * sees is blank, still {@code change-me} or shorter than {@value #MIN_LENGTH} characters: {@code
 * TRACKER_API_TOKEN} and {@code TRACKER_HASH_SALT} here, the database password ({@code
 * TRACKER_APP_PASSWORD}) in {@link DatabasePasswordCheck} when the connection details are created
 * (test properties for the database arrive only then). Never logs the values.
 *
 * <p>{@code tracker.secrets.min-length} lowers the length rule; only the test profile sets it (its
 * fixed token, salt and Testcontainers password are short). It is not mapped to an environment
 * variable.
 */
@Component
public final class StartupSecretsCheck implements BeanFactoryPostProcessor, EnvironmentAware {

  /** Shortest accepted secret. */
  public static final int MIN_LENGTH = 16;

  /** Property of the length rule (test profile only). */
  static final String MIN_LENGTH_PROPERTY = "tracker.secrets.min-length";

  /** The secrets checked here: environment variable and property. */
  static final String[][] SECRETS = {
    {"TRACKER_API_TOKEN", "tracker.api.token"},
    {"TRACKER_HASH_SALT", "tracker.hash-salt"},
  };

  private Environment environment;

  @Override
  public void setEnvironment(Environment environment) {
    this.environment = environment;
  }

  @Override
  public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
    Binder binder = Binder.get(environment);
    int minLength = minLength(environment);
    for (String[] secret : SECRETS) {
      requireSecret(
          secret[0], secret[1], binder.bind(secret[1], String.class).orElse(null), minLength);
    }
  }

  /** {@code tracker.secrets.min-length}, else {@value #MIN_LENGTH}. */
  static int minLength(Environment environment) {
    return Binder.get(environment).bind(MIN_LENGTH_PROPERTY, Integer.class).orElse(MIN_LENGTH);
  }

  /** {@link #requireSecret(String, String, String, int)} with {@value #MIN_LENGTH}. */
  public static void requireSecret(String envName, String property, String value) {
    requireSecret(envName, property, value, MIN_LENGTH);
  }

  /**
   * Throws if {@code value} is null, blank, {@code change-me} (any case) or shorter than {@code
   * minLength} characters (after stripping).
   *
   * @throws IllegalStateException naming the environment variable, never the value
   */
  public static void requireSecret(String envName, String property, String value, int minLength) {
    String v = value == null ? "" : value.strip();
    String problem = null;
    if (v.isEmpty()) {
      problem = "blank";
    } else if (v.toLowerCase(Locale.ROOT).equals("change-me")) {
      problem = "still 'change-me'";
    } else if (v.length() < minLength) {
      problem = "shorter than " + minLength + " characters";
    }
    if (problem != null) {
      throw new IllegalStateException(
          envName
              + " ("
              + property
              + ") is "
              + problem
              + ". Set a real value in .env before starting, e.g. from"
              + " python -c \"import secrets; print(secrets.token_urlsafe(32))\".");
    }
  }
}
