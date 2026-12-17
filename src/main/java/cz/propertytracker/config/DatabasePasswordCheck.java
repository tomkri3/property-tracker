package cz.propertytracker.config;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The database part of {@link StartupSecretsCheck}: fails startup when the JDBC connection details
 * are created, before any connection is opened, if the password ({@code TRACKER_APP_PASSWORD}) is
 * blank, {@code change-me} or shorter than {@value StartupSecretsCheck#MIN_LENGTH} characters. A
 * bean post-processor rather than a factory post-processor, because the connection details (in
 * tests: the Testcontainers properties) only exist then. Never logs the value.
 */
@Component
public final class DatabasePasswordCheck implements BeanPostProcessor, EnvironmentAware {

  private Environment environment;

  @Override
  public void setEnvironment(Environment environment) {
    this.environment = environment;
  }

  @Override
  public Object postProcessAfterInitialization(Object bean, String beanName) {
    if (bean instanceof JdbcConnectionDetails details) {
      StartupSecretsCheck.requireSecret(
          "TRACKER_APP_PASSWORD",
          "spring.datasource.password",
          details.getPassword(),
          StartupSecretsCheck.minLength(environment));
    }
    return bean;
  }
}
