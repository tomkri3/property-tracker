package cz.propertytracker.web.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class WebPasswordCheckTest {

  static final String GOOD = "a-real-password-1234";

  @Test
  void aWeakPasswordStopsTheStart() {
    assertThatThrownBy(() -> WebPasswordCheck.check("owner", null, 16))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("WEB_PASSWORD")
        .hasMessageContaining("blank");
    assertThatThrownBy(() -> WebPasswordCheck.check("owner", "  ", 16))
        .hasMessageContaining("blank");
    assertThatThrownBy(() -> WebPasswordCheck.check("owner", "Change-Me", 16))
        .hasMessageContaining("change-me");
    assertThatThrownBy(() -> WebPasswordCheck.check("owner", "short-password1", 16))
        .hasMessageContaining("shorter than 16");
  }

  @Test
  void theMessageNeverShowsTheValue() {
    assertThatThrownBy(() -> WebPasswordCheck.check("owner", "secret-but-short", 17))
        .hasMessageNotContaining("secret-but-short");
  }

  @Test
  void theUserNameMustBeSet() {
    assertThatThrownBy(() -> WebPasswordCheck.check(null, GOOD, 16))
        .hasMessageStartingWith("WEB_USERNAME")
        .hasMessageContaining("blank");
    assertThatThrownBy(() -> WebPasswordCheck.check("change-me", GOOD, 16))
        .hasMessageStartingWith("WEB_USERNAME")
        .hasMessageContaining("change-me");
  }

  @Test
  void aPasswordOfMoreThan72BytesIsRefusedWithAClearMessage() {
    String exactly72 = "a".repeat(72);
    assertThatCode(() -> WebPasswordCheck.check("owner", exactly72, 16)).doesNotThrowAnyException();
    String tooLong = "a".repeat(73);
    assertThatThrownBy(() -> WebPasswordCheck.check("owner", tooLong, 16))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("WEB_PASSWORD")
        .hasMessageContaining("longer than 72 bytes")
        .hasMessageNotContaining(tooLong);
    // 37 two-byte letters are 74 bytes but only 37 characters
    String accented = "ž".repeat(37);
    assertThatThrownBy(() -> WebPasswordCheck.check("owner", accented, 16))
        .hasMessageContaining("longer than 72 bytes");
    assertThatCode(() -> WebPasswordCheck.check("owner", "ž".repeat(36), 16))
        .doesNotThrowAnyException();
  }

  @Test
  void aGoodLoginPasses() {
    assertThatCode(() -> WebPasswordCheck.check("owner", GOOD, 16)).doesNotThrowAnyException();
    // the test profile lowers the length rule
    assertThatCode(() -> WebPasswordCheck.check("test-user", "x", 1)).doesNotThrowAnyException();
  }
}
