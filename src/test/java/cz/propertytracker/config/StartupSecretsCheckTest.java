package cz.propertytracker.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.mock.env.MockEnvironment;

class StartupSecretsCheckTest {

  static final String TOKEN = "t0ken-value-0123456789";
  static final String SALT = "s4lt-value-0123456789";
  static final String DB_PASSWORD = "db-password-0123456789";

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"", "   ", "change-me", "CHANGE-ME", " change-me ", "short", "fifteen-chars-x"})
  void rejectsPlaceholderAndShortValues(String value) {
    assertThatThrownBy(() -> StartupSecretsCheck.requireSecret("X_ENV", "x.prop", value))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("X_ENV");
  }

  @Test
  void acceptsRealValueAndNeverEchoesIt() {
    assertThatCode(() -> StartupSecretsCheck.requireSecret("X_ENV", "x.prop", "sixteen-chars-xy"))
        .doesNotThrowAnyException();
    assertThatThrownBy(() -> StartupSecretsCheck.requireSecret("X_ENV", "x.prop", "secret-123"))
        .hasMessageContaining("shorter than 16 characters")
        .hasMessageNotContaining("secret-123");
  }

  MockEnvironment complete() {
    return new MockEnvironment()
        .withProperty("tracker.api.token", TOKEN)
        .withProperty("tracker.hash-salt", SALT);
  }

  void check(MockEnvironment env) {
    StartupSecretsCheck check = new StartupSecretsCheck();
    check.setEnvironment(env);
    check.postProcessBeanFactory(new DefaultListableBeanFactory());
  }

  @Test
  void failsWhenTheSaltIsMissing() {
    MockEnvironment env = new MockEnvironment().withProperty("tracker.api.token", TOKEN);
    assertThatThrownBy(() -> check(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("TRACKER_HASH_SALT")
        .hasMessageNotContaining(TOKEN);
  }

  /** The database password, checked when the connection details are created. */
  static void checkDatabase(String password, MockEnvironment env) {
    DatabasePasswordCheck check = new DatabasePasswordCheck();
    check.setEnvironment(env);
    JdbcConnectionDetails details =
        new JdbcConnectionDetails() {
          @Override
          public String getUsername() {
            return "tracker_app";
          }

          @Override
          public String getPassword() {
            return password;
          }

          @Override
          public String getJdbcUrl() {
            return "jdbc:postgresql://db:5432/tracker";
          }
        };
    check.postProcessAfterInitialization(details, "jdbcConnectionDetails");
  }

  @Test
  void failsOnABlankPlaceholderOrShortDatabasePassword() {
    MockEnvironment env = complete();
    assertThatThrownBy(() -> checkDatabase("", env))
        .hasMessageContaining("TRACKER_APP_PASSWORD")
        .hasMessageContaining("blank");
    assertThatThrownBy(() -> checkDatabase(null, env)).hasMessageContaining("TRACKER_APP_PASSWORD");
    assertThatThrownBy(() -> checkDatabase("change-me", env))
        .hasMessageContaining("TRACKER_APP_PASSWORD");
    assertThatThrownBy(() -> checkDatabase("pw123", env))
        .hasMessageContaining("TRACKER_APP_PASSWORD")
        .hasMessageNotContaining("pw123");
    assertThatCode(() -> checkDatabase(DB_PASSWORD, env)).doesNotThrowAnyException();
    assertThatCode(() -> new DatabasePasswordCheck().postProcessAfterInitialization("x", "other"))
        .doesNotThrowAnyException();
  }

  @Test
  void failsOnAShortToken() {
    assertThatThrownBy(() -> check(complete().withProperty("tracker.api.token", "abc")))
        .hasMessageContaining("TRACKER_API_TOKEN")
        .hasMessageContaining("shorter than 16");
  }

  @Test
  void passesWhenAllAreSet() {
    assertThatCode(() -> check(complete())).doesNotThrowAnyException();
  }

  @Test
  void theTestProfileMayLowerTheLengthButNeverAllowsBlankOrChangeMe() {
    MockEnvironment shortButSet =
        new MockEnvironment()
            .withProperty("tracker.secrets.min-length", "1")
            .withProperty("tracker.api.token", "test-api-token")
            .withProperty("tracker.hash-salt", "test-hash-salt");
    assertThatCode(() -> check(shortButSet)).doesNotThrowAnyException();
    assertThatCode(() -> checkDatabase("test", shortButSet)).doesNotThrowAnyException();
    assertThatThrownBy(() -> checkDatabase("", shortButSet))
        .hasMessageContaining("TRACKER_APP_PASSWORD");
    assertThatThrownBy(() -> check(shortButSet.withProperty("tracker.hash-salt", "change-me")))
        .hasMessageContaining("TRACKER_HASH_SALT");
  }
}
