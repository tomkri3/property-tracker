package cz.propertytracker.crawl.http;

import cz.propertytracker.config.TrackerProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;
import java.util.zip.GZIPInputStream;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * The {@link PoliteHttpClient} on Apache HttpClient 5 (classic API). Behaviour as specified in
 * docs/CONTRACTS.md §2:
 *
 * <ul>
 *   <li>{@link HostPolicy} before any I/O, for the request and every redirect hop;
 *   <li>per-session request cap (every try, retry and redirect hop counts; robots.txt does not);
 *   <li>robots.txt through {@link RobotsGuard} for every request and hop (sreality skips it only
 *       with the owner's opt-in, see {@link HostPolicy#skipsRobots});
 *   <li>per-host pacing across all sessions ({@link HostPacer}), keyed by the lower-case host name,
 *       so an http and an https request to the same host (or two ports) are paced together;
 *   <li>redirects followed here, up to {@code max-redirects} hops;
 *   <li>403/429 → {@link SourceBlockedException}, and the host cools down: until the response's
 *       {@code Retry-After} (seconds or an HTTP date; at least {@link #MIN_BLOCK_COOLDOWN}, at most
 *       {@link #MAX_BLOCK_COOLDOWN}), else for {@link #DEFAULT_BLOCK_COOLDOWN}, every request to
 *       it, from any session (crawl runs, the watchlist refresher, admin calls), throws {@link
 *       SourceBlockedException} before any I/O. The state is in memory: a restart forgets it;
 *   <li>IO errors, timeouts and 5xx retried with backoff; other 4xx except 404/410 → {@link
 *       FetchFailedException};
 *   <li>{@code Accept-Encoding: gzip} (decoded here), no cookies, configured User-Agent and
 *       timeouts;
 *   <li>one INFO line per request: {@code http source= run= host= method=GET uri= status= ms=
 *       bytes= attempt=k/N hop=h}.
 * </ul>
 */
public class DefaultPoliteHttpClient implements PoliteHttpClient, AutoCloseable {

  /** MDC key the runner sets to the crawl_run id; logged with every request. */
  public static final String MDC_RUN = "run";

  /** Largest response body accepted (decoded). */
  static final int MAX_BODY_BYTES = 32 * 1024 * 1024;

  /** How long a host that answered 403 or 429 without {@code Retry-After} is left alone. */
  public static final Duration DEFAULT_BLOCK_COOLDOWN = Duration.ofHours(6);

  /** Shortest cooldown, also for a {@code Retry-After} of 0 or a date in the past. */
  public static final Duration MIN_BLOCK_COOLDOWN = Duration.ofMinutes(1);

  /** Longest cooldown, whatever {@code Retry-After} says. */
  public static final Duration MAX_BLOCK_COOLDOWN = Duration.ofDays(7);

  /** A host that answered 403 or 429, and until when it is left alone. */
  private record Block(Instant until, int status, URI uri) {}

  private static final Logger log = LoggerFactory.getLogger(DefaultPoliteHttpClient.class);

  private final TrackerProperties.Http settings;
  private final HostPolicy policy;
  private final RobotsGuard robots;
  private final HostPacer pacer;
  private final CloseableHttpClient http;
  private final List<Consumer<RequestEvent>> listeners = new CopyOnWriteArrayList<>();
  private final AtomicLong requestsSent = new AtomicLong();
  private final Clock clock;
  private final ConcurrentHashMap<String, Block> blocks = new ConcurrentHashMap<>();

  /**
   * @param settings {@code tracker.http}
   * @param policy host policy
   * @param robots robots.txt cache
   */
  public DefaultPoliteHttpClient(
      TrackerProperties.Http settings, HostPolicy policy, RobotsGuard robots) {
    this(settings, policy, robots, Clock.systemUTC());
  }

  /**
   * @param clock time source of the 403/429 cooldown
   */
  public DefaultPoliteHttpClient(
      TrackerProperties.Http settings, HostPolicy policy, RobotsGuard robots, Clock clock) {
    this(settings, policy, robots, RandomGenerator.getDefault(), clock);
  }

  DefaultPoliteHttpClient(
      TrackerProperties.Http settings,
      HostPolicy policy,
      RobotsGuard robots,
      RandomGenerator random) {
    this(settings, policy, robots, random, Clock.systemUTC());
  }

  DefaultPoliteHttpClient(
      TrackerProperties.Http settings,
      HostPolicy policy,
      RobotsGuard robots,
      RandomGenerator random,
      Clock clock) {
    this.clock = Objects.requireNonNull(clock, "clock");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.policy = Objects.requireNonNull(policy, "policy");
    this.robots = Objects.requireNonNull(robots, "robots");
    if (settings.userAgent() == null || settings.userAgent().isBlank()) {
      throw new IllegalStateException("tracker.http.user-agent (CRAWL_USER_AGENT) is not set");
    }
    if (settings.maxAttempts() < 1) {
      throw new IllegalStateException("tracker.http.max-attempts must be >= 1");
    }
    this.pacer =
        new HostPacer(settings.minDelay(), settings.jitter(), robots::crawlDelayOfHost, random);
    Duration connect = orDefault(settings.connectTimeout(), Duration.ofSeconds(10));
    Duration read = orDefault(settings.readTimeout(), Duration.ofSeconds(30));
    this.http =
        HttpClients.custom()
            .setConnectionManager(
                PoolingHttpClientConnectionManagerBuilder.create()
                    .setDefaultConnectionConfig(
                        ConnectionConfig.custom()
                            .setConnectTimeout(Timeout.of(connect))
                            .setSocketTimeout(Timeout.of(read))
                            .build())
                    .setMaxConnPerRoute(2)
                    .setMaxConnTotal(20)
                    .build())
            .setDefaultRequestConfig(
                RequestConfig.custom().setResponseTimeout(Timeout.of(read)).build())
            .disableRedirectHandling()
            .disableCookieManagement()
            .disableAutomaticRetries()
            .disableContentCompression()
            .disableDefaultUserAgent()
            .disableAuthCaching()
            .build();
  }

  @Override
  public HttpSession openSession(String source, int requestCap) {
    Objects.requireNonNull(source, "source");
    if (requestCap < 0) {
      throw new IllegalArgumentException("requestCap must be >= 0");
    }
    return new Session(source, requestCap);
  }

  /** Receives every request (also robots.txt fetches and failed tries). */
  public void addListener(Consumer<RequestEvent> listener) {
    listeners.add(Objects.requireNonNull(listener));
  }

  /** Removes a listener added with {@link #addListener}. */
  public void removeListener(Consumer<RequestEvent> listener) {
    listeners.remove(listener);
  }

  /** Requests sent by this client since it started, robots.txt fetches included. */
  public long requestsSent() {
    return requestsSent.get();
  }

  /** The host policy in force. */
  public HostPolicy policy() {
    return policy;
  }

  /**
   * Until when {@code host} is left alone after a 403 or 429, if it still is.
   *
   * @param host host name, any case
   */
  public Optional<Instant> blockedUntil(String host) {
    Block b = blocks.get(host == null ? "" : host.toLowerCase(Locale.ROOT));
    return b == null || !clock.instant().isBefore(b.until())
        ? Optional.empty()
        : Optional.of(b.until());
  }

  /** The pacing key of a URI: its lower-case host name (scheme and port do not matter). */
  static String paceKey(URI uri) {
    return host(uri);
  }

  /** Throws without I/O if the URI's host is cooling down after a 403 or 429. */
  private void checkNotBlocked(String source, URI uri) {
    String host = host(uri);
    Block b = blocks.get(host);
    if (b == null) {
      return;
    }
    if (!clock.instant().isBefore(b.until())) {
      blocks.remove(host, b);
      log.info("http host={} cooldown over (was blocked until {})", host, b.until());
      return;
    }
    log.warn(
        "http source={} run={} host={} uri={} refused without a request: blocked until {} after"
            + " HTTP {}",
        source,
        MDC.get(MDC_RUN),
        host,
        uri,
        b.until(),
        b.status());
    throw new SourceBlockedException(host, b.status(), uri, b.until());
  }

  /** Records a 403/429 from {@code uri}'s host and returns the exception to throw. */
  private SourceBlockedException blocked(
      String source, URI uri, int status, Optional<String> retryAfter) {
    String host = host(uri);
    Instant now = clock.instant();
    Duration cooldown = cooldown(retryAfter.orElse(null), now);
    Instant until = now.plus(cooldown);
    Block block =
        blocks.merge(
            host,
            new Block(until, status, uri),
            (old, neu) -> old.until().isAfter(neu.until()) ? old : neu);
    log.warn(
        "http source={} run={} host={} uri={} status={} blocked: no request to this host until {}"
            + " (cooldown {}, Retry-After \"{}\")",
        source,
        MDC.get(MDC_RUN),
        host,
        uri,
        status,
        block.until(),
        cooldown,
        retryAfter.orElse("-"));
    return new SourceBlockedException(host, status, uri, block.until());
  }

  /**
   * The cooldown after a 403/429: {@code Retry-After} in seconds or as an HTTP date, clamped to
   * [{@link #MIN_BLOCK_COOLDOWN}, {@link #MAX_BLOCK_COOLDOWN}], else {@link
   * #DEFAULT_BLOCK_COOLDOWN}. Seconds with 13 or more digits are more than the maximum (FIX-D;
   * before, they fell back to the default).
   */
  static Duration cooldown(String retryAfter, Instant now) {
    Duration d = null;
    if (retryAfter != null && !retryAfter.isBlank()) {
      String v = retryAfter.strip();
      if (v.matches("\\d+")) {
        d = v.length() > 12 ? MAX_BLOCK_COOLDOWN : Duration.ofSeconds(Long.parseLong(v));
      } else {
        try {
          d = Duration.between(now, ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME));
        } catch (DateTimeParseException e) {
          d = null;
        }
      }
    }
    if (d == null) {
      return DEFAULT_BLOCK_COOLDOWN;
    }
    if (d.compareTo(MIN_BLOCK_COOLDOWN) < 0) {
      return MIN_BLOCK_COOLDOWN;
    }
    return d.compareTo(MAX_BLOCK_COOLDOWN) > 0 ? MAX_BLOCK_COOLDOWN : d;
  }

  @Override
  public void close() {
    http.close(CloseMode.GRACEFUL);
  }

  // ---------------------------------------------------------------------------------------------

  private record Exchange(int status, Map<String, List<String>> headers, byte[] body) {
    Optional<String> header(String name) {
      for (Map.Entry<String, List<String>> e : headers.entrySet()) {
        if (e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) {
          return Optional.of(e.getValue().getFirst());
        }
      }
      return Optional.empty();
    }
  }

  private final class Session implements HttpSession {
    private final String source;
    private final int cap;
    private final AtomicInteger made = new AtomicInteger();

    Session(String source, int cap) {
      this.source = source;
      this.cap = cap;
    }

    @Override
    public HttpResponse get(URI u) {
      return get(u, FetchOptions.DEFAULT);
    }

    @Override
    public HttpResponse get(URI u, FetchOptions o) {
      Objects.requireNonNull(u, "uri");
      FetchOptions options = o == null ? FetchOptions.DEFAULT : o;
      URI current = u;
      List<URI> redirects = new ArrayList<>();
      for (int hop = 0; ; hop++) {
        policy.check(source, current);
        checkNotBlocked(source, current);
        Exchange ex = fetchWithRetries(current, options.headers(), hop);
        Optional<String> location = ex.header("Location");
        if (options.followRedirects() && isRedirect(ex.status()) && location.isPresent()) {
          if (hop >= settings.maxRedirects()) {
            throw new FetchFailedException(
                u, ex.status(), "more than " + settings.maxRedirects() + " redirects", null);
          }
          URI next = resolve(current, location.get(), u, ex.status());
          redirects.add(next);
          current = next;
          continue;
        }
        return new HttpResponse(ex.status(), u, current, redirects, ex.headers(), ex.body());
      }
    }

    @Override
    public int requestsMade() {
      return made.get();
    }

    private Exchange fetchWithRetries(URI uri, Map<String, String> headers, int hop) {
      int maxAttempts = settings.maxAttempts();
      Integer lastStatus = null;
      Exception lastError = null;
      for (int attempt = 1; attempt <= maxAttempts; attempt++) {
        if (attempt > 1) {
          sleep(backoff(attempt), uri);
          checkNotBlocked(source, uri);
        }
        if (made.get() >= cap) {
          throw new RequestBudgetExceededException(source, cap);
        }
        if (attempt == 1) {
          checkRobots(uri);
        }
        Exchange ex;
        try {
          // counted in the host's slot, right before the I/O: a request the cooldown refuses
          // there (FIX-D) is not counted; a 403/429 throws from there
          ex =
              DefaultPoliteHttpClient.this.paced(
                  source, uri, headers, attempt, maxAttempts, hop, false, made::incrementAndGet);
        } catch (IOException e) {
          lastError = e;
          lastStatus = null;
          continue;
        }
        int status = ex.status();
        if (status >= 500) {
          lastStatus = status;
          lastError = null;
          continue;
        }
        if (status >= 400 && status != 404 && status != 410) {
          throw new FetchFailedException(uri, status, "HTTP " + status, null);
        }
        return ex;
      }
      throw new FetchFailedException(
          uri,
          lastStatus,
          "gave up after " + maxAttempts + " attempt" + (maxAttempts == 1 ? "" : "s"),
          lastError);
    }

    private void checkRobots(URI uri) {
      if (policy.skipsRobots(host(uri))) {
        return;
      }
      if (!robots.isAllowed(uri, robotsUri -> fetchRobots(robotsUri, source))) {
        throw new RobotsDisallowedException(uri);
      }
    }
  }

  /** The robots.txt fetch for {@link RobotsGuard}: paced, host-checked per hop, not counted. */
  private RobotsGuard.RobotsResponse fetchRobots(URI robotsUri, String source) throws IOException {
    URI current = robotsUri;
    for (int hop = 0; hop <= settings.maxRedirects(); hop++) {
      if (hop > 0) {
        try {
          policy.check(source, current);
        } catch (HostNotAllowedException e) {
          log.warn("robots redirect to a host outside the policy: {}", current);
          return new RobotsGuard.RobotsResponse(599, null, null);
        }
      }
      checkNotBlocked(source, current);
      Exchange ex = paced(source, current, Map.of(), 1, 1, hop, true, () -> {});
      Optional<String> location = ex.header("Location");
      if (isRedirect(ex.status()) && location.isPresent()) {
        try {
          current = current.resolve(new URI(location.get().strip()));
        } catch (URISyntaxException | IllegalArgumentException e) {
          return new RobotsGuard.RobotsResponse(ex.status(), null, null);
        }
        continue;
      }
      return new RobotsGuard.RobotsResponse(
          ex.status(), ex.body(), ex.header("Content-Type").orElse(null));
    }
    return new RobotsGuard.RobotsResponse(310, null, null);
  }

  /**
   * One request in the host's slot ({@link HostPacer}). FIX-D: the cooldown is checked again here,
   * right before the I/O, because a session may have queued for the slot before another session's
   * 403/429; and a 403/429 starts the cooldown before the slot is released, so the next session in
   * the queue sees it. {@code onSend} runs only when the request is really sent (the session's
   * request count).
   *
   * @throws SourceBlockedException if the host is cooling down, or the response is 403/429
   */
  private Exchange paced(
      String source,
      URI uri,
      Map<String, String> headers,
      int attempt,
      int maxAttempts,
      int hop,
      boolean robot,
      Runnable onSend)
      throws IOException {
    try {
      return pacer.paced(
          paceKey(uri),
          () -> {
            checkNotBlocked(source, uri);
            onSend.run();
            Exchange ex = execute(source, uri, headers, attempt, maxAttempts, hop, robot);
            if (ex.status() == 403 || ex.status() == 429) {
              throw blocked(source, uri, ex.status(), ex.header("Retry-After"));
            }
            return ex;
          });
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("interrupted while waiting for " + uri.getHost());
    }
  }

  private Exchange execute(
      String source,
      URI uri,
      Map<String, String> headers,
      int attempt,
      int maxAttempts,
      int hop,
      boolean robot)
      throws IOException {
    HttpGet get = new HttpGet(uri);
    headers.forEach((name, value) -> {
      String n = name.toLowerCase(Locale.ROOT);
      if (!n.equals("user-agent") && !n.equals("accept-encoding") && !n.equals("cookie")) {
        get.setHeader(name, value);
      }
    });
    get.setHeader("User-Agent", settings.userAgent());
    get.setHeader("Accept-Encoding", "gzip");
    requestsSent.incrementAndGet();
    long start = System.nanoTime();
    try {
      Exchange ex =
          http.execute(
              get,
              response -> {
                Map<String, List<String>> map = new LinkedHashMap<>();
                for (Header h : response.getHeaders()) {
                  map.computeIfAbsent(h.getName(), k -> new ArrayList<>()).add(h.getValue());
                }
                byte[] body = readBody(response.getEntity(), map);
                return new Exchange(response.getCode(), map, body);
              });
      emit(
          source,
          uri,
          ex.status(),
          start,
          ex.body().length,
          attempt,
          maxAttempts,
          hop,
          robot,
          null);
      return ex;
    } catch (IOException e) {
      emit(source, uri, null, start, 0, attempt, maxAttempts, hop, robot, e.toString());
      throw e;
    }
  }

  private void emit(
      String source,
      URI uri,
      Integer status,
      long start,
      int bytes,
      int attempt,
      int maxAttempts,
      int hop,
      boolean robot,
      String error) {
    long end = System.nanoTime();
    String run = MDC.get(MDC_RUN);
    RequestEvent event =
        new RequestEvent(
            source,
            run,
            RobotsGuard.originOf(uri),
            uri,
            status,
            start,
            end,
            bytes,
            attempt,
            maxAttempts,
            hop,
            robot,
            error);
    if (error == null) {
      log.info(
          "http source={} run={} host={} method=GET uri={} status={} ms={} bytes={} attempt={}/{}"
              + " hop={}{}",
          source,
          run,
          uri.getHost(),
          uri,
          status,
          event.millis(),
          bytes,
          attempt,
          maxAttempts,
          hop,
          robot ? " robots=true" : "");
    } else {
      log.warn(
          "http source={} run={} host={} method=GET uri={} status=- ms={} bytes=0 attempt={}/{}"
              + " hop={}{} error=\"{}\"",
          source,
          run,
          uri.getHost(),
          uri,
          event.millis(),
          attempt,
          maxAttempts,
          hop,
          robot ? " robots=true" : "",
          error);
    }
    for (Consumer<RequestEvent> l : listeners) {
      try {
        l.accept(event);
      } catch (RuntimeException e) {
        log.debug("request listener failed", e);
      }
    }
  }

  private static byte[] readBody(HttpEntity entity, Map<String, List<String>> headers)
      throws IOException {
    if (entity == null) {
      return new byte[0];
    }
    boolean gzip = false;
    for (Map.Entry<String, List<String>> e : headers.entrySet()) {
      if (e.getKey().equalsIgnoreCase("Content-Encoding")) {
        for (String v : e.getValue()) {
          String enc = v.toLowerCase(Locale.ROOT);
          gzip |= enc.contains("gzip");
        }
      }
    }
    try (InputStream raw = entity.getContent()) {
      if (raw == null) {
        return new byte[0];
      }
      InputStream in = gzip ? new GZIPInputStream(raw) : raw;
      return readLimited(in);
    }
  }

  private static byte[] readLimited(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[16 * 1024];
    int total = 0;
    int n;
    while ((n = in.read(buf)) != -1) {
      total += n;
      if (total > MAX_BODY_BYTES) {
        throw new IOException("response body larger than " + MAX_BODY_BYTES + " bytes");
      }
      out.write(buf, 0, n);
    }
    return out.toByteArray();
  }

  private Duration backoff(int attempt) {
    List<Duration> backoff = settings.retryBackoff();
    if (backoff == null || backoff.isEmpty()) {
      return Duration.ZERO;
    }
    return backoff.get(Math.min(attempt - 2, backoff.size() - 1));
  }

  private static void sleep(Duration d, URI uri) {
    if (d.isZero() || d.isNegative()) {
      return;
    }
    try {
      TimeUnit.NANOSECONDS.sleep(d.toNanos());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new FetchFailedException(uri, null, "interrupted during retry backoff", e);
    }
  }

  private static boolean isRedirect(int status) {
    return status >= 300 && status < 400 && status != 304;
  }

  private static URI resolve(URI current, String location, URI original, int status) {
    try {
      URI next = current.resolve(new URI(location.strip()));
      if (next.getHost() == null) {
        throw new URISyntaxException(location, "no host");
      }
      return next;
    } catch (URISyntaxException | IllegalArgumentException e) {
      throw new FetchFailedException(original, status, "invalid redirect Location", e);
    }
  }

  private static String host(URI uri) {
    return uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
  }

  private static Duration orDefault(Duration d, Duration fallback) {
    return d == null || d.isZero() || d.isNegative() ? fallback : d;
  }
}
