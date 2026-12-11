package cz.propertytracker.crawl.testing;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * A controllable clock for lifecycle and runner tests. Every {@link #instant()} call moves the time
 * on by one millisecond, so consecutive events (seen, run start, marking) are strictly ordered;
 * {@link #set} and {@link #advance} jump.
 */
public final class TestClock extends Clock {

  private Instant now;

  public TestClock(Instant start) {
    this.now = start;
  }

  /** Jumps to {@code instant}. */
  public synchronized void set(Instant instant) {
    now = instant;
  }

  /** Moves the time on by {@code d}. */
  public synchronized void advance(Duration d) {
    now = now.plus(d);
  }

  /** The current time without ticking. */
  public synchronized Instant peek() {
    return now;
  }

  @Override
  public synchronized Instant instant() {
    Instant current = now;
    now = now.plusMillis(1);
    return current;
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    return this;
  }
}
