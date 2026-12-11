package cz.propertytracker.crawl.http;

import crawlercommons.robots.BaseRobotRules;
import crawlercommons.robots.SimpleRobotRules;
import crawlercommons.robots.SimpleRobotRules.RobotRulesMode;
import crawlercommons.robots.SimpleRobotRulesParser;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * robots.txt enforcement, one cached rule set per {@code scheme://host:port}.
 *
 * <ul>
 *   <li>Fetched on first use through the {@link Fetcher} the client passes in (paced like every
 *       request, not counted against the session cap), parsed with crawler-commons {@link
 *       SimpleRobotRulesParser} for the agent name = first token of the User-Agent before {@code
 *       /}.
 *   <li>2xx → the rules, cached for {@code robots-cache-ttl} (24 h).
 *   <li>4xx → allow all (cached 24 h). 403 and 429 never get here: the fetcher throws {@link
 *       SourceBlockedException} for them, as for any request.
 *   <li>5xx, an IO error, or a redirect chain that does not end in a response → disallow all,
 *       cached for the shorter {@link #FAILURE_TTL} so a passing outage does not block a host for a
 *       day.
 *   <li>{@code Crawl-delay} is exposed through {@link #crawlDelay(URI)}; the pacer uses it when it
 *       is larger than {@code min-delay}.
 * </ul>
 */
public class RobotsGuard {

  /** How long a failed robots.txt fetch (5xx, IO error) keeps a host disallowed. */
  public static final Duration FAILURE_TTL = Duration.ofMinutes(10);

  private static final Logger log = LoggerFactory.getLogger(RobotsGuard.class);

  /** Fetches {@code robots.txt}; implemented by the client (paced, host-checked, logged). */
  @FunctionalInterface
  public interface Fetcher {

    /**
     * Fetches {@code robotsUri}, following redirects.
     *
     * @throws IOException on a network error (→ disallow all)
     * @throws SourceBlockedException on 403 or 429
     */
    RobotsResponse fetch(URI robotsUri) throws IOException;
  }

  /**
   * A fetched robots.txt.
   *
   * @param status final HTTP status; a 3xx means the redirect chain did not end
   * @param body body bytes (never null)
   * @param contentType Content-Type header or null
   */
  public record RobotsResponse(int status, byte[] body, String contentType) {
    public RobotsResponse {
      body = body == null ? new byte[0] : body;
    }
  }

  private record Entry(BaseRobotRules rules, Instant expiresAt, String origin) {}

  private final String agentName;
  private final Duration ttl;
  private final Clock clock;
  private final ConcurrentHashMap<String, Entry> cache = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

  /**
   * @param userAgent the client's User-Agent; its first token before {@code /} is the robots agent
   * @param ttl how long fetched rules are cached
   * @param clock time source for the cache
   */
  public RobotsGuard(String userAgent, Duration ttl, Clock clock) {
    this.agentName = agentName(userAgent);
    this.ttl = ttl == null ? Duration.ofHours(24) : ttl;
    this.clock = clock;
  }

  /** The robots agent name: the first token of the User-Agent before {@code /}, lower case. */
  public static String agentName(String userAgent) {
    String ua = userAgent == null ? "" : userAgent.strip();
    int end = 0;
    while (end < ua.length() && ua.charAt(end) != '/' && !Character.isWhitespace(ua.charAt(end))) {
      end++;
    }
    String name = ua.substring(0, end).toLowerCase(Locale.ROOT);
    if (name.isEmpty()) {
      throw new IllegalArgumentException("User-Agent has no product token: " + userAgent);
    }
    return name;
  }

  /** The cache key and robots origin of a URI: {@code scheme://host:port}. */
  public static String originOf(URI uri) {
    String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
    int port = uri.getPort() != -1 ? uri.getPort() : scheme.equals("https") ? 443 : 80;
    return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port;
  }

  /** {@code <scheme>://<host>[:port]/robots.txt} for the URI's origin. */
  public static URI robotsUri(URI uri) {
    String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
    String port = uri.getPort() == -1 ? "" : ":" + uri.getPort();
    return URI.create(
        scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + port + "/robots.txt");
  }

  /**
   * True if robots.txt allows {@code uri} for our agent; fetches robots.txt through {@code fetcher}
   * when the host's rules are not cached or expired.
   *
   * @throws SourceBlockedException if the robots.txt fetch answers 403 or 429
   */
  public boolean isAllowed(URI uri, Fetcher fetcher) {
    return rules(uri, fetcher).isAllowed(uri.toString());
  }

  /**
   * The host's {@code Crawl-delay} from cached rules, if any (never fetches).
   *
   * @return empty when unknown, not set or not positive
   */
  public Optional<Duration> crawlDelay(URI uri) {
    return crawlDelay(originOf(uri));
  }

  /** {@link #crawlDelay(URI)} for an {@link #originOf} key. */
  public Optional<Duration> crawlDelay(String origin) {
    Entry e = cache.get(origin);
    if (e == null) {
      return Optional.empty();
    }
    long ms = e.rules().getCrawlDelay();
    return ms > 0 ? Optional.of(Duration.ofMillis(ms)) : Optional.empty();
  }

  /**
   * The largest cached {@code Crawl-delay} of any origin of {@code host} (http, https, any port):
   * the pacer keys by host name, so the strictest rule of the host applies.
   *
   * @param host lower-case host name
   */
  public Optional<Duration> crawlDelayOfHost(String host) {
    Optional<Duration> max = Optional.empty();
    for (Entry e : cache.values()) {
      if (!host.equals(hostOf(e.origin()))) {
        continue;
      }
      long ms = e.rules().getCrawlDelay();
      if (ms > 0 && (max.isEmpty() || max.get().toMillis() < ms)) {
        max = Optional.of(Duration.ofMillis(ms));
      }
    }
    return max;
  }

  /** The host of an {@link #originOf} key ({@code scheme://host:port}). */
  private static String hostOf(String origin) {
    int start = origin.indexOf("://") + 3;
    int end = origin.lastIndexOf(':');
    return end > start ? origin.substring(start, end) : origin.substring(start);
  }

  /** Drops every cached rule set (tests). */
  public void clear() {
    cache.clear();
  }

  private BaseRobotRules rules(URI uri, Fetcher fetcher) {
    String origin = originOf(uri);
    Entry e = cache.get(origin);
    if (e != null && clock.instant().isBefore(e.expiresAt())) {
      return e.rules();
    }
    ReentrantLock lock = locks.computeIfAbsent(origin, k -> new ReentrantLock());
    lock.lock();
    try {
      e = cache.get(origin);
      if (e != null && clock.instant().isBefore(e.expiresAt())) {
        return e.rules();
      }
      Entry fresh = fetch(uri, origin, fetcher);
      cache.put(origin, fresh);
      return fresh.rules();
    } finally {
      lock.unlock();
    }
  }

  private Entry fetch(URI uri, String origin, Fetcher fetcher) {
    URI robots = robotsUri(uri);
    Instant now = clock.instant();
    RobotsResponse response;
    try {
      response = fetcher.fetch(robots);
    } catch (IOException ex) {
      log.warn(
          "robots origin={} result=disallow-all reason=io-error error={}", origin, ex.toString());
      return new Entry(
          new SimpleRobotRules(RobotRulesMode.ALLOW_NONE), now.plus(FAILURE_TTL), origin);
    }
    int status = response.status();
    if (status >= 200 && status < 300) {
      SimpleRobotRulesParser parser = new SimpleRobotRulesParser();
      BaseRobotRules rules =
          parser.parseContent(
              robots.toString(), response.body(), response.contentType(), List.of(agentName));
      log.info(
          "robots origin={} status={} result=parsed crawlDelayMs={} allowAll={} allowNone={}",
          origin,
          status,
          rules.getCrawlDelay() > 0 ? rules.getCrawlDelay() : 0,
          rules.isAllowAll(),
          rules.isAllowNone());
      return new Entry(rules, now.plus(ttl), origin);
    }
    if (status >= 400 && status < 500) {
      log.info("robots origin={} status={} result=allow-all", origin, status);
      return new Entry(new SimpleRobotRules(RobotRulesMode.ALLOW_ALL), now.plus(ttl), origin);
    }
    log.warn("robots origin={} status={} result=disallow-all", origin, status);
    return new Entry(
        new SimpleRobotRules(RobotRulesMode.ALLOW_NONE), now.plus(FAILURE_TTL), origin);
  }
}
