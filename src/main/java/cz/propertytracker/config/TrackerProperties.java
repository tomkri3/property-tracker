package cz.propertytracker.config;

import cz.propertytracker.source.CrawlMode;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.convert.DurationUnit;

/**
 * All {@code tracker.*} settings. Every value comes from {@code application.yml}, which maps the
 * environment variables explicitly; docs/CONTRACTS.md has the key-to-property table.
 *
 * <p>Adapter-specific settings do not belong here: put them under {@code tracker.sources.<code>.*}
 * in {@code config/sources/<code>.yml} and bind them with your own {@code @ConfigurationProperties}
 * record in your package (unknown keys are ignored by this class).
 */
@ConfigurationProperties("tracker")
public record TrackerProperties(
    Api api,
    String hashSalt,
    Http http,
    Crawl crawl,
    @DefaultValue Map<String, Source> sources,
    Watchlist watchlist,
    Interest interest) {

  /** The {@link Source} settings for an adapter code; throws if the code is not configured. */
  public Source source(String code) {
    Source s = sources.get(code);
    if (s == null) {
      throw new IllegalArgumentException("no tracker.sources." + code + " configured");
    }
    return s;
  }

  /**
   * REST API settings.
   *
   * @param token bearer token for every non-health endpoint ({@code TRACKER_API_TOKEN})
   */
  public record Api(String token) {}

  /**
   * {@code PoliteHttpClient} settings.
   *
   * @param userAgent User-Agent header; its first token is the robots.txt agent name
   * @param minDelay minimum gap per host after the previous response
   * @param jitter upper bound of the uniform random extra gap
   * @param maxAttempts total tries per request (first try included) for IO errors, timeouts, 5xx
   * @param retryBackoff wait before try 2, 3, …; the last value repeats
   * @param connectTimeout TCP connect timeout
   * @param readTimeout socket read timeout
   * @param maxRedirects most redirect hops followed per request
   * @param robotsCacheTtl how long a host's robots.txt is cached
   * @param allowedHosts if non-empty, the only hosts any session may contact (tests: localhost); if
   *     empty, the hosts of the enabled adapters
   */
  public record Http(
      String userAgent,
      @DurationUnit(ChronoUnit.MILLIS) Duration minDelay,
      @DurationUnit(ChronoUnit.MILLIS) Duration jitter,
      int maxAttempts,
      @DefaultValue List<Duration> retryBackoff,
      Duration connectTimeout,
      Duration readTimeout,
      int maxRedirects,
      Duration robotsCacheTtl,
      @DefaultValue List<String> allowedHosts) {}

  /**
   * Scheduling and run settings.
   *
   * @param onStartup run every enabled source once right after startup
   * @param scheduleEnabled register the cron schedules at all
   * @param zone time zone of the crons and of "Europe/Prague dates"
   * @param cron the daily crawl cron (default 04:30: FULL of every source), referenced by {@code
   *     tracker.sources.*.schedule}
   * @param dailyCron the second daily cron (default 05:45: RE/MAX RECONCILE), referenced by {@code
   *     tracker.sources.*.schedule}
   * @param detailCapPerRun most detail fetches per source per run
   * @param completenessTolerancePct allowed gap between itemsScanned and siteTotal, in percent
   */
  public record Crawl(
      boolean onStartup,
      boolean scheduleEnabled,
      ZoneId zone,
      String cron,
      String dailyCron,
      int detailCapPerRun,
      double completenessTolerancePct) {}

  /**
   * One source ({@code tracker.sources.<code>}).
   *
   * @param enabled crawl this source ({@code SOURCES_<CODE>_ENABLED})
   * @param baseUrl scheme + host the adapter builds its URLs from (tests point it at WireMock)
   * @param requestCap request cap of one crawl session
   * @param tolerancePct per-source completeness tolerance; null = {@code
   *     tracker.crawl.completeness-tolerance-pct}
   * @param maxPages most list pages per partition and run; null = unlimited
   * @param schedule when to run which mode
   */
  public record Source(
      boolean enabled,
      URI baseUrl,
      int requestCap,
      Double tolerancePct,
      Integer maxPages,
      @DefaultValue List<Schedule> schedule) {

    /** {@link #tolerancePct()} or the global default. */
    public double effectiveTolerancePct(Crawl crawl) {
      return tolerancePct != null ? tolerancePct : crawl.completenessTolerancePct();
    }
  }

  /**
   * One schedule entry of a source.
   *
   * @param cron Spring cron expression, evaluated in {@code tracker.crawl.zone}
   * @param mode crawl mode to run
   */
  public record Schedule(String cron, CrawlMode mode) {}

  /**
   * Watchlist settings.
   *
   * @param srealityEnabled refresh watched sreality listings (off: stored but never fetched)
   * @param refreshCron when the watchlist refresher runs
   * @param maxFetchesPerDay most live page fetches that adds to the watchlist may cause per {@code
   *     tracker.crawl.zone} day; above it an add is stored without a fetch
   * @param maxActive most actively watched listings; an add above it is refused
   */
  public record Watchlist(
      boolean srealityEnabled,
      String refreshCron,
      @DefaultValue("30") int maxFetchesPerDay,
      @DefaultValue("200") int maxActive) {}

  /**
   * Interest filter, written to {@code interest_profile} on startup. Null or empty = no limit.
   *
   * @param flat the FLAT profile
   * @param house the HOUSE profile
   * @param land the LAND (building plot) profile
   * @param districts okresy (Česká pošta spelling) for both profiles; empty = all of MSK
   */
  public record Interest(Flat flat, House house, Land land, @DefaultValue List<String> districts) {

    /** FLAT profile. */
    public record Flat(
        Long maxPriceCzk,
        BigDecimal minAreaM2,
        @DefaultValue List<String> dispositions,
        boolean topFloorOnly,
        boolean includeUnknownFloor) {}

    /** HOUSE profile. */
    public record House(Long maxPriceCzk, BigDecimal minLandM2) {}

    /** LAND profile: building plots. */
    public record Land(Long minPriceCzk, Long maxPriceCzk, BigDecimal minLandM2) {}
  }
}
