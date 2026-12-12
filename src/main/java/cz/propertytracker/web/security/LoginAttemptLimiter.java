package cz.propertytracker.web.security;

import cz.propertytracker.web.WebProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The login lockout: after {@code max} failed logins from one client address within {@code window},
 * that address may not log in (not even with the right password) until its oldest counted failure
 * is older than the window. A successful login clears the address. Kept in memory (a restart
 * forgets it) and bounded to {@value #MAX_ADDRESSES} addresses (the least recently used goes
 * first). Logins are rare, so the methods simply synchronise.
 *
 * <p>The address is the TCP peer ({@code getRemoteAddr()}); forwarding headers are never trusted.
 * Behind Docker Desktop's port publishing every LAN client may share one peer address, so the
 * lockout then applies to all clients together.
 */
@Component
public class LoginAttemptLimiter {

  /** Most client addresses tracked at once. */
  static final int MAX_ADDRESSES = 10_000;

  private static final Logger log = LoggerFactory.getLogger(LoginAttemptLimiter.class);

  private final int max;
  private final Duration window;
  private final Clock clock;

  private final Map<String, Deque<Instant>> failures =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Deque<Instant>> eldest) {
          return size() > MAX_ADDRESSES;
        }
      };

  @Autowired
  public LoginAttemptLimiter(WebProperties properties, Clock clock) {
    this(properties.maxFailedLogins(), properties.failedLoginWindow(), clock);
  }

  public LoginAttemptLimiter(int max, Duration window, Clock clock) {
    if (max < 1 || window == null || window.isNegative() || window.isZero()) {
      throw new IllegalArgumentException("the lockout needs max >= 1 and a positive window");
    }
    this.max = max;
    this.window = window;
    this.clock = clock;
  }

  /** True if {@code address} may not log in now. */
  public synchronized boolean isLocked(String address) {
    Deque<Instant> times = recent(address);
    return times != null && times.size() >= max;
  }

  /**
   * Counts a failed login of {@code address}.
   *
   * @return true if the address is locked now
   */
  public synchronized boolean recordFailure(String address) {
    Deque<Instant> times = recent(address);
    if (times == null) {
      times = new ArrayDeque<>();
      failures.put(address, times);
    }
    times.addLast(clock.instant());
    while (times.size() > max) {
      times.removeFirst();
    }
    boolean locked = times.size() >= max;
    if (locked) {
      log.warn("web login locked for address {} after {} failed logins", address, max);
    }
    return locked;
  }

  /** A successful login clears the address. */
  public synchronized void recordSuccess(String address) {
    failures.remove(address);
  }

  /** Number of addresses with counted failures (tests). */
  synchronized int trackedAddresses() {
    return failures.size();
  }

  /** Forgets every address (tests). */
  public synchronized void clear() {
    failures.clear();
  }

  /** The failures of {@code address} within the window, or null (expired ones are dropped). */
  private Deque<Instant> recent(String address) {
    Deque<Instant> times = failures.get(address);
    if (times == null) {
      return null;
    }
    Instant cutoff = clock.instant().minus(window);
    while (!times.isEmpty() && !times.peekFirst().isAfter(cutoff)) {
      times.removeFirst();
    }
    if (times.isEmpty()) {
      failures.remove(address);
      return null;
    }
    return times;
  }
}
