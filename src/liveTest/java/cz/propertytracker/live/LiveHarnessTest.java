package cz.propertytracker.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.http.DefaultPoliteHttpClient;
import cz.propertytracker.crawl.http.HostNotAllowedException;
import cz.propertytracker.crawl.http.HostPolicy;
import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.http.HttpSession;
import cz.propertytracker.crawl.http.RequestEvent;
import cz.propertytracker.crawl.http.RobotsGuard;
import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.SourceAdapter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Live smoke run of one adapter against the real site through the real {@link
 * DefaultPoliteHttpClient} (robots.txt, pacing, User-Agent and host policy as in production). No
 * database: summaries go to a {@link CollectingSink}.
 *
 * <pre>
 * ./gradlew liveTest -Plive.source=idnes -Plive.maxPages=1 -Plive.details=2
 * </pre>
 *
 * Prints the parsed summaries, a sample of details, the request log and the per-host gaps, also to
 * {@code build/reports/live/<source>-<time>.txt}. Fails on any parse error or exception.
 *
 * <p><b>sreality</b> is refused with zero requests unless the owner opted in ({@code
 * SOURCES_SREALITY_ENABLED=true} or {@code WATCHLIST_SREALITY_ENABLED=true} in the environment).
 * For a source without an adapter yet, the harness only probes the client: robots.txt and the base
 * URL's home page (2 requests).
 */
@EnabledIfSystemProperty(named = "live.source", matches = ".+")
class LiveHarnessTest {

  private final StringBuilder out = new StringBuilder();
  private final List<RequestEvent> events = Collections.synchronizedList(new ArrayList<>());

  @Test
  void runTheAdapterAgainstTheRealSite() {
    String source = System.getProperty("live.source").strip().toLowerCase(Locale.ROOT);
    int maxPages = Integer.parseInt(System.getProperty("live.maxPages", "1").strip());
    int details = Integer.parseInt(System.getProperty("live.details", "2").strip());
    line("live source=%s maxPages=%d details=%d", source, maxPages, details);

    try (ConfigurableApplicationContext ctx =
        new SpringApplicationBuilder(LiveHarnessConfiguration.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .run(
                // command-line arguments outrank application.yml (builder properties do not)
                "--tracker.hash-salt=live-harness-not-stored",
                "--tracker.api.token=live-harness-unused",
                "--tracker.crawl.schedule-enabled=false",
                "--tracker.crawl.on-startup=false")) {
      TrackerProperties properties = ctx.getBean(TrackerProperties.class);
      DefaultPoliteHttpClient client = ctx.getBean(DefaultPoliteHttpClient.class);
      client.addListener(events::add);
      try {
        run(source, maxPages, details, properties, client, ctx);
      } finally {
        report(source);
      }
    }
  }

  private void run(
      String source,
      int maxPages,
      int details,
      TrackerProperties properties,
      DefaultPoliteHttpClient client,
      ConfigurableApplicationContext ctx) {
    if (HostPolicy.SREALITY.equals(source) && !HostPolicy.srealityOptIn(properties)) {
      try {
        client.openSession(source, 1).get(URI.create("https://www.sreality.cz/robots.txt"));
      } catch (HostNotAllowedException expected) {
        line("sreality: HostNotAllowedException before any I/O, as expected");
      }
      line("requests made: %d", client.requestsSent());
      assertThat(client.requestsSent()).isZero();
      fail(
          "refused: sreality is disabled (SOURCES_SREALITY_ENABLED and WATCHLIST_SREALITY_ENABLED"
              + " are false); 0 requests made. Enabling it is the owner's decision (PLAN.md 10.5).");
    }
    TrackerProperties.Source settings = properties.sources().get(source);
    if (settings == null) {
      fail("no tracker.sources." + source + " configured");
    }
    Map<String, SourceAdapter> adapters =
        ctx.getBeansOfType(SourceAdapter.class).values().stream()
            .collect(Collectors.toMap(SourceAdapter::code, a -> a));
    SourceAdapter adapter = adapters.get(source);
    if (adapter == null) {
      probe(source, settings, properties);
      return;
    }
    if (!settings.enabled() && !HostPolicy.SREALITY.equals(source)) {
      fail(
          "source "
              + source
              + " is disabled (SOURCES_"
              + source.toUpperCase(Locale.ROOT)
              + "_ENABLED)");
    }
    HttpSession session = client.openSession(source, settings.requestCap());
    TestCrawlContext crawlContext = TestCrawlContext.of(session).withMaxPages(maxPages);
    List<ListingSummary> all = new ArrayList<>();
    int parseErrors = 0;
    List<String> problems = new ArrayList<>();
    for (Partition p : adapter.partitions()) {
      CollectingSink sink = new CollectingSink();
      try {
        CrawlResult r = adapter.crawl(p, CrawlMode.FULL, crawlContext, sink);
        parseErrors += r.parseErrors();
        line(
            "%n== %s: siteTotal=%s pages=%d scanned=%d reachedEnd=%s parseErrors=%d reason=%s"
                + " summaries=%d duplicates=%d",
            p.key(),
            r.siteTotal(),
            r.pagesFetched(),
            r.itemsScanned(),
            r.reachedEnd(),
            r.parseErrors(),
            r.incompleteReason(),
            sink.summaries().size(),
            sink.duplicates());
      } catch (RuntimeException e) {
        problems.add(p.key() + ": " + e);
        line("%n== %s: FAILED %s", p.key(), e);
      }
      for (ListingSummary s : sink.summaries()) {
        line("  %s", s);
      }
      all.addAll(sink.summaries());
    }
    line("%n== details (%d of %d summaries)", Math.min(details, all.size()), all.size());
    for (ListingSummary s : all.stream().limit(details).toList()) {
      try {
        DetailResult d =
            adapter.fetchDetail(new ListingRef(0, s.externalId(), s.url(), s.type()), crawlContext);
        line("  %s -> %s", s.externalId(), d);
        if (d instanceof DetailResult.Error e) {
          problems.add("detail " + s.externalId() + ": " + e.message());
        }
      } catch (RuntimeException e) {
        problems.add("detail " + s.externalId() + ": " + e);
        line("  %s -> FAILED %s", s.externalId(), e);
      }
    }
    line("%nsession requests=%d (cap %d)", session.requestsMade(), settings.requestCap());
    assertThat(problems).as("exceptions and detail errors").isEmpty();
    assertThat(parseErrors).as("parse errors").isZero();
  }

  /** No adapter yet: robots.txt and the home page through the real client class. */
  private void probe(String source, TrackerProperties.Source settings, TrackerProperties props) {
    URI base = settings.baseUrl();
    line("no adapter bean for %s yet: probing the client against %s", source, base);
    TrackerProperties.Http h = props.http();
    TrackerProperties.Http probeSettings =
        new TrackerProperties.Http(
            h.userAgent(),
            h.minDelay(),
            h.jitter(),
            h.maxAttempts(),
            h.retryBackoff(),
            h.connectTimeout(),
            h.readTimeout(),
            h.maxRedirects(),
            h.robotsCacheTtl(),
            List.of(base.getHost()));
    HostPolicy policy =
        new HostPolicy(
            List.of(base.getHost()), Map.of(), HostPolicy.srealityOptIn(props), List::of);
    try (DefaultPoliteHttpClient probe =
        new DefaultPoliteHttpClient(
            probeSettings,
            policy,
            new RobotsGuard(h.userAgent(), h.robotsCacheTtl(), Clock.systemUTC()))) {
      probe.addListener(events::add);
      HttpResponse r = probe.openSession(source, 2).get(base.resolve("/"));
      line(
          "home page: status=%d bytes=%d final=%s contentType=%s",
          r.status(), r.body().length, r.finalUri(), r.header("Content-Type").orElse("-"));
      assertThat(r.status()).isBetween(200, 299);
      long minGapMs = minGapMs();
      assertThat(minGapMs)
          .as("gap between requests to one host")
          .isGreaterThanOrEqualTo(h.minDelay().toMillis());
    }
  }

  // --- report --------------------------------------------------------------------------------

  private long minGapMs() {
    return gaps().values().stream()
        .flatMap(List::stream)
        .mapToLong(Long::longValue)
        .min()
        .orElse(Long.MAX_VALUE);
  }

  /** Gaps between consecutive requests per origin, in ms (end of one to start of the next). */
  private Map<String, List<Long>> gaps() {
    Map<String, List<RequestEvent>> byOrigin = new TreeMap<>();
    synchronized (events) {
      for (RequestEvent e : events) {
        byOrigin.computeIfAbsent(e.origin(), k -> new ArrayList<>()).add(e);
      }
    }
    Map<String, List<Long>> gaps = new TreeMap<>();
    byOrigin.forEach((origin, list) -> {
      list.sort(Comparator.comparingLong(RequestEvent::startNanos));
      List<Long> g = new ArrayList<>();
      for (int i = 1; i < list.size(); i++) {
        g.add((list.get(i).startNanos() - list.get(i - 1).endNanos()) / 1_000_000);
      }
      gaps.put(origin, g);
    });
    return gaps;
  }

  private void report(String source) {
    line("%n== request log (%d requests)", events.size());
    synchronized (events) {
      for (RequestEvent e : events) {
        line(
            "  %s %s status=%s ms=%d bytes=%d attempt=%d/%d hop=%d%s",
            e.robots() ? "robots" : "GET   ",
            e.uri(),
            e.status() == null ? "-" : e.status(),
            e.millis(),
            e.bytes(),
            e.attempt(),
            e.maxAttempts(),
            e.hop(),
            e.error() == null ? "" : " error=" + e.error());
      }
    }
    line("%n== per-host gaps (ms, end of a response to the start of the next request)");
    gaps()
        .forEach((origin, g) -> {
          LongSummaryStatistics st = g.stream().mapToLong(Long::longValue).summaryStatistics();
          line(
              "  %s requests=%d minGap=%s maxGap=%s",
              origin,
              g.size() + 1,
              g.isEmpty() ? "-" : String.valueOf(st.getMin()),
              g.isEmpty() ? "-" : String.valueOf(st.getMax()));
        });
    String text = out.toString();
    System.out.println(text);
    try {
      Path dir = Path.of("build", "reports", "live");
      Files.createDirectories(dir);
      String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
      Path file = dir.resolve(source + "-" + stamp + ".txt");
      Files.writeString(file, text, StandardCharsets.UTF_8);
      System.out.println("report: " + file.toAbsolutePath());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void line(String format, Object... args) {
    out.append(String.format(Locale.ROOT, format, args)).append('\n');
  }
}
