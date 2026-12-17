package cz.propertytracker.mcp;

import cz.propertytracker.config.StartupSecretsCheck;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Fails startup, before any bean is created, if {@code TRACKER_MCP_TOKEN} is blank, {@code
 * change-me}, shorter than {@code tracker.secrets.min-length} (16; the test profile lowers it), or
 * equal to {@code TRACKER_API_TOKEN}: the MCP client must never hold the admin token. Never logs a
 * value.
 */
@Component
public final class McpTokenCheck implements BeanFactoryPostProcessor, EnvironmentAware {

  static final String MCP_PROPERTY = "tracker.mcp.token";
  static final String API_PROPERTY = "tracker.api.token";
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
        binder.bind(MCP_PROPERTY, String.class).orElse(null),
        binder.bind(API_PROPERTY, String.class).orElse(null),
        binder.bind(MIN_LENGTH_PROPERTY, Integer.class).orElse(StartupSecretsCheck.MIN_LENGTH));
  }

  /**
   * @throws IllegalStateException naming the environment variable, never the value
   */
  static void check(String mcpToken, String apiToken, int minLength) {
    StartupSecretsCheck.requireSecret("TRACKER_MCP_TOKEN", MCP_PROPERTY, mcpToken, minLength);
    if (apiToken != null
        && MessageDigest.isEqual(
            mcpToken.strip().getBytes(StandardCharsets.UTF_8),
            apiToken.strip().getBytes(StandardCharsets.UTF_8))) {
      throw new IllegalStateException(
          "TRACKER_MCP_TOKEN ("
              + MCP_PROPERTY
              + ") is the same as TRACKER_API_TOKEN. The MCP client must not hold the admin token;"
              + " set a token of its own in .env.");
    }
  }
}
