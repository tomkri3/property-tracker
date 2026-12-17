package cz.propertytracker.crawl.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.support.FixtureLoader;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * {@link RobotsGuard} against the saved robots.txt of the five sources (docs/PLAN.md §10), plus
 * caching and failure handling.
 */
class RobotsGuardTest {

  static final String UA = "property-tracker/0.1 (private, non-commercial)";

  final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T10:00:00Z"));
  final RobotsGuard guard = new RobotsGuard(UA, Duration.ofHours(24), clock);

  /** Serves the fixture {@code robots/<name>.txt} with its sidecar status and Content-Type. */
  static RobotsGuard.Fetcher fixture(String name, AtomicInteger calls) {
    return uri -> {
      calls.incrementAndGet();
      HttpResponse r = FixtureLoader.load("robots", name + ".txt", uri);
      return new RobotsGuard.RobotsResponse(
          r.status(), r.body(), r.header("Content-Type").orElse(null));
    };
  }

  boolean allowed(String fixture, String url) {
    return guard.isAllowed(URI.create(url), fixture(fixture, new AtomicInteger()));
  }

  @Test
  void idnesAllowsPlainPagingButNotPagingWithSort() {
    String base = "https://reality.idnes.cz/s/prodej/byty/moravskoslezsky-kraj/";
    assertThat(allowed("idnes", base)).isTrue();
    assertThat(allowed("idnes", base + "?page=1")).isTrue();
    assertThat(allowed("idnes", base + "?page=70")).isTrue();
    assertThat(
            allowed(
                "idnes", "https://reality.idnes.cz/s/prodej/domy/moravskoslezsky-kraj/?page=57"))
        .isTrue();
    assertThat(
            allowed(
                "idnes",
                "https://reality.idnes.cz/detail/prodej/byt/ostrava-poruba/6af57d7baaaa000000000054/"))
        .isTrue();
    assertThat(allowed("idnes", base + "?page=2&sort=price")).isFalse();
    assertThat(allowed("idnes", base + "?s-qc%5BsubtypeFlat%5D%5B0%5D=2k%7C3k")).isFalse();
  }

  @Test
  void bazosAllowsCategoryPathsButNotSearch() {
    assertThat(allowed("bazos", "https://reality.bazos.cz/prodam/byt/")).isTrue();
    assertThat(allowed("bazos", "https://reality.bazos.cz/prodam/byt/40/")).isTrue();
    assertThat(allowed("bazos", "https://reality.bazos.cz/prodam/dum/8160/")).isTrue();
    assertThat(allowed("bazos", "https://reality.bazos.cz/inzerat/900000025/byt-2-kk.php"))
        .isTrue();
    assertThat(allowed("bazos", "https://reality.bazos.cz/prodam/byt/?hledat=ostrava")).isFalse();
    assertThat(allowed("bazos", "https://reality.bazos.cz/?hledat=byt&hlokalita=70030")).isFalse();
    assertThat(allowed("bazos", "https://reality.bazos.cz/prodam/byt/?order=1")).isFalse();
  }

  @Test
  void remaxDisallowsRpc() {
    assertThat(
            allowed(
                "remax",
                "https://www.remax-czech.cz/reality/byty/prodej/moravskoslezky-kraj/?stranka=2"))
        .isTrue();
    assertThat(allowed("remax", "https://www.remax-czech.cz/reality/detail/900124/")).isTrue();
    assertThat(allowed("remax", "https://www.remax-czech.cz/rpc/listing")).isFalse();
    assertThat(allowed("remax", "https://www.remax-czech.cz/reality/en/flats/")).isFalse();
  }

  @Test
  void bezrealitkyAllowsTheListingRoute() {
    assertThat(
            allowed(
                "bezrealitky",
                "https://www.bezrealitky.cz/vypis/nabidka-prodej/byt/moravskoslezsky-kraj?page=2"))
        .isTrue();
    assertThat(
            allowed(
                "bezrealitky",
                "https://www.bezrealitky.cz/nemovitosti-byty-domy/9000033-nabidka-prodej-bytu"))
        .isTrue();
    assertThat(allowed("bezrealitky", "https://www.bezrealitky.cz/vyhledat?offerType=PRODEJ"))
        .isFalse();
    assertThat(allowed("bezrealitky", "https://www.bezrealitky.cz/search?x=1")).isFalse();
  }

  @Test
  void srealityDisallowsEverything() {
    assertThat(allowed("sreality", "https://www.sreality.cz/")).isFalse();
    assertThat(allowed("sreality", "https://www.sreality.cz/api/v1/estates/search")).isFalse();
    assertThat(allowed("sreality", "https://www.sreality.cz/hledani/prodej/byty")).isFalse();
  }

  @Test
  void rulesAreCachedForTheTtlThenRefetched() {
    AtomicInteger calls = new AtomicInteger();
    RobotsGuard.Fetcher f = fixture("remax", calls);
    URI page = URI.create("https://www.remax-czech.cz/reality/detail/1/");
    guard.isAllowed(page, f);
    guard.isAllowed(URI.create("https://www.remax-czech.cz/rpc/x"), f);
    assertThat(calls).hasValue(1);

    clock.advance(Duration.ofHours(23));
    guard.isAllowed(page, f);
    assertThat(calls).hasValue(1);

    clock.advance(Duration.ofHours(2));
    guard.isAllowed(page, f);
    assertThat(calls).hasValue(2);
  }

  @Test
  void cacheIsPerSchemeHostAndPort() {
    AtomicInteger calls = new AtomicInteger();
    RobotsGuard.Fetcher f = fixture("remax", calls);
    guard.isAllowed(URI.create("https://www.remax-czech.cz/a"), f);
    guard.isAllowed(URI.create("http://www.remax-czech.cz/a"), f);
    guard.isAllowed(URI.create("https://www.remax-czech.cz:8443/a"), f);
    guard.isAllowed(URI.create("https://WWW.remax-czech.cz:443/b"), f);
    assertThat(calls).hasValue(3);
  }

  @Test
  void clientErrorAllowsAllServerErrorDisallowsAllForAShortTime() {
    URI uri = URI.create("https://a.example/x");
    assertThat(guard.isAllowed(uri, u -> new RobotsGuard.RobotsResponse(404, null, null))).isTrue();

    AtomicInteger calls = new AtomicInteger();
    URI other = URI.create("https://b.example/x");
    RobotsGuard.Fetcher failing =
        u -> {
          calls.incrementAndGet();
          return new RobotsGuard.RobotsResponse(503, null, null);
        };
    assertThat(guard.isAllowed(other, failing)).isFalse();
    assertThat(guard.isAllowed(other, failing)).isFalse();
    assertThat(calls).hasValue(1);
    clock.advance(RobotsGuard.FAILURE_TTL.plusSeconds(1));
    guard.isAllowed(other, failing);
    assertThat(calls).hasValue(2);
  }

  @Test
  void ioErrorDisallowsAll() {
    assertThat(
            guard.isAllowed(
                URI.create("https://c.example/x"),
                u -> {
                  throw new IOException("connection reset");
                }))
        .isFalse();
  }

  @Test
  void blockedRobotsFetchPropagatesAndIsNotCached() {
    URI uri = URI.create("https://d.example/x");
    assertThatThrownBy(() ->
            guard.isAllowed(
                uri,
                u -> {
                  throw new SourceBlockedException("d.example", 429, u);
                }))
        .isInstanceOf(SourceBlockedException.class);
    assertThat(guard.isAllowed(uri, u -> new RobotsGuard.RobotsResponse(404, null, null))).isTrue();
  }

  @Test
  void crawlDelayIsExposedInMilliseconds() {
    URI uri = URI.create("https://e.example/x");
    guard.isAllowed(
        uri,
        u ->
            new RobotsGuard.RobotsResponse(
                200, "User-agent: *\nCrawl-delay: 5\nDisallow: /no\n".getBytes(), "text/plain"));
    assertThat(guard.crawlDelay(uri)).contains(Duration.ofSeconds(5));
    assertThat(guard.crawlDelay(URI.create("https://unknown.example/"))).isEmpty();
  }

  @Test
  void robotsUriAndOrigin() {
    assertThat(RobotsGuard.robotsUri(URI.create("http://localhost:8089/a/b?c=d")))
        .isEqualTo(URI.create("http://localhost:8089/robots.txt"));
    assertThat(RobotsGuard.originOf(URI.create("https://Reality.idnes.cz/s/")))
        .isEqualTo("https://reality.idnes.cz:443");
  }

  /** A clock the test can move forward. */
  static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant start) {
      this.now = start;
    }

    void advance(Duration d) {
      now = now.plus(d);
    }

    @Override
    public java.time.ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
