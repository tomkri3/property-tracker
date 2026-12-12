package cz.propertytracker.crawl.http;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.random.RandomGenerator;

/**
 * Serialises requests per host across all sessions and threads: at most one request in flight per
 * key, and the next one starts at least {@code max(minDelay, crawlDelay) + U(0, jitter)} after the
 * previous response ended (body read). The gap is drawn when a request ends, so it also applies
 * after a failed request. The client keys by the lower-case host name (FIX-A; before: scheme, host
 * and port, so an http → https hop to the same host got no gap).
 */
final class HostPacer {

  /** Work done while holding a host's slot. */
  @FunctionalInterface
  interface Exchange<T, E extends Exception> {
    T run() throws E;
  }

  private static final class Gate {
    final ReentrantLock lock = new ReentrantLock(true);
    long nextStartNanos;
    boolean used;
  }

  private final long minDelayNanos;
  private final long jitterNanos;
  private final Function<String, Optional<Duration>> crawlDelayOf;
  private final RandomGenerator random;
  private final ConcurrentHashMap<String, Gate> gates = new ConcurrentHashMap<>();

  /**
   * @param minDelay minimum gap after a response
   * @param jitter upper bound of the uniform extra gap
   * @param crawlDelayOf robots.txt Crawl-delay per key, used when larger than {@code minDelay}
   * @param random source of the jitter
   */
  HostPacer(
      Duration minDelay,
      Duration jitter,
      Function<String, Optional<Duration>> crawlDelayOf,
      RandomGenerator random) {
    this.minDelayNanos = Math.max(0, nanos(minDelay));
    this.jitterNanos = Math.max(0, nanos(jitter));
    this.crawlDelayOf = crawlDelayOf;
    this.random = random;
  }

  /**
   * Runs {@code exchange} in {@code originKey}'s slot, after waiting out the gap.
   *
   * @throws InterruptedException if interrupted while waiting
   */
  <T, E extends Exception> T paced(String originKey, Exchange<T, E> exchange)
      throws E, InterruptedException {
    Gate gate = gates.computeIfAbsent(originKey, k -> new Gate());
    gate.lock.lockInterruptibly();
    try {
      if (gate.used) {
        long wait = gate.nextStartNanos - System.nanoTime();
        if (wait > 0) {
          TimeUnit.NANOSECONDS.sleep(wait);
        }
      }
      try {
        return exchange.run();
      } finally {
        gate.used = true;
        gate.nextStartNanos = System.nanoTime() + gapNanos(originKey);
      }
    } finally {
      gate.lock.unlock();
    }
  }

  /** The gap to wait after a response from {@code originKey}: base delay plus jitter. */
  long gapNanos(String originKey) {
    long base = minDelayNanos;
    Optional<Duration> crawlDelay = crawlDelayOf.apply(originKey);
    if (crawlDelay.isPresent()) {
      base = Math.max(base, nanos(crawlDelay.get()));
    }
    long jitter = jitterNanos == 0 ? 0 : random.nextLong(jitterNanos + 1);
    return base + jitter;
  }

  private static long nanos(Duration d) {
    return d == null ? 0 : d.toNanos();
  }
}
