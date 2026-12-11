package cz.propertytracker.web.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class LoginAttemptLimiterTest {

  static final class MutableClock extends Clock {
    Instant now = Instant.parse("2026-12-11T10:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  final MutableClock clock = new MutableClock();
  final LoginAttemptLimiter limiter = new LoginAttemptLimiter(3, Duration.ofMinutes(15), clock);

  @Test
  void theMaxthFailureLocksTheAddressOnly() {
    assertThat(limiter.recordFailure("203.0.113.1")).isFalse();
    assertThat(limiter.recordFailure("203.0.113.1")).isFalse();
    assertThat(limiter.isLocked("203.0.113.1")).isFalse();
    assertThat(limiter.recordFailure("203.0.113.1")).isTrue();
    assertThat(limiter.isLocked("203.0.113.1")).isTrue();
    assertThat(limiter.isLocked("203.0.113.2")).isFalse();
  }

  @Test
  void theLockEndsWhenTheOldestFailureLeavesTheWindow() {
    limiter.recordFailure("a");
    clock.now = clock.now.plus(Duration.ofMinutes(5));
    limiter.recordFailure("a");
    limiter.recordFailure("a");
    assertThat(limiter.isLocked("a")).isTrue();

    clock.now = clock.now.plus(Duration.ofMinutes(10)); // the first failure is 15 min old now
    assertThat(limiter.isLocked("a")).isFalse();
    assertThat(limiter.recordFailure("a")).isTrue(); // the two later ones still count
    clock.now = clock.now.plus(Duration.ofMinutes(16));
    assertThat(limiter.isLocked("a")).isFalse();
  }

  @Test
  void aSuccessfulLoginClearsTheAddress() {
    limiter.recordFailure("a");
    limiter.recordFailure("a");
    limiter.recordSuccess("a");
    assertThat(limiter.recordFailure("a")).isFalse();
  }

  @Test
  void theNumberOfAddressesIsBounded() {
    for (int i = 0; i <= LoginAttemptLimiter.MAX_ADDRESSES; i++) {
      limiter.recordFailure("first");
      limiter.recordFailure("first");
      limiter.recordFailure("first");
      limiter.recordFailure("addr-" + i);
    }
    assertThat(limiter.trackedAddresses()).isEqualTo(LoginAttemptLimiter.MAX_ADDRESSES);
    // "first" is used again and again, so it is never the eldest and stays locked
    assertThat(limiter.isLocked("first")).isTrue();
  }

  @Test
  void settingsAreChecked() {
    assertThatThrownBy(() -> new LoginAttemptLimiter(0, Duration.ofMinutes(1), clock))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new LoginAttemptLimiter(1, Duration.ZERO, clock))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
