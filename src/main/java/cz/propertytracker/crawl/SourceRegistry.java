package cz.propertytracker.crawl;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.http.HostPolicy;
import cz.propertytracker.source.SourceAdapter;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Every {@link SourceAdapter} bean, by code, with its enabled flag. Adapters are always beans (so
 * the watchlist can recognise URLs of disabled sources); whether a source may be crawled is decided
 * here: {@code tracker.sources.<code>.enabled}. sreality crawls only with {@code
 * SOURCES_SREALITY_ENABLED=true}; {@code WATCHLIST_SREALITY_ENABLED} only opens its hosts to the
 * watchlist refresher (see {@link HostPolicy}).
 */
@Component
public class SourceRegistry {

  private static final Logger log = LoggerFactory.getLogger(SourceRegistry.class);

  private final Map<String, SourceAdapter> adapters;
  private final TrackerProperties properties;

  public SourceRegistry(List<SourceAdapter> adapters, TrackerProperties properties) {
    Map<String, SourceAdapter> byCode = new LinkedHashMap<>();
    adapters.stream()
        .sorted(Comparator.comparing(SourceAdapter::code))
        .forEach(a -> {
          SourceAdapter previous = byCode.putIfAbsent(a.code(), a);
          if (previous != null) {
            throw new IllegalStateException(
                "two adapters with code " + a.code() + ": " + previous + ", " + a);
          }
          if (properties.sources().get(a.code()) == null) {
            log.warn(
                "adapter {} has no tracker.sources.{} settings; it stays disabled",
                a.code(),
                a.code());
          }
        });
    this.adapters = Map.copyOf(byCode);
    this.properties = properties;
  }

  /** Every adapter, ordered by code. */
  public List<SourceAdapter> all() {
    return adapters.values().stream().sorted(Comparator.comparing(SourceAdapter::code)).toList();
  }

  /** The adapter with this code, enabled or not. */
  public Optional<SourceAdapter> find(String code) {
    return Optional.ofNullable(code == null ? null : adapters.get(code));
  }

  /** True if the adapter exists and {@code tracker.sources.<code>.enabled} is true. */
  public boolean isEnabled(String code) {
    TrackerProperties.Source s = code == null ? null : properties.sources().get(code);
    return adapters.containsKey(code) && s != null && s.enabled();
  }

  /** The enabled adapters, ordered by code. */
  public List<SourceAdapter> enabled() {
    return all().stream().filter(a -> isEnabled(a.code())).toList();
  }

  /**
   * The adapter, if it may be crawled.
   *
   * @throws CrawlRejectedException UNKNOWN_SOURCE or SOURCE_DISABLED
   */
  public SourceAdapter requireEnabled(String code) {
    SourceAdapter adapter =
        find(code)
            .orElseThrow(() ->
                new CrawlRejectedException(
                    CrawlRejectedException.Reason.UNKNOWN_SOURCE, "unknown source: " + code));
    if (!isEnabled(code)) {
      throw new CrawlRejectedException(
          CrawlRejectedException.Reason.SOURCE_DISABLED, "source is disabled: " + code);
    }
    return adapter;
  }

  /** {@code tracker.sources.<code>}; throws if not configured. */
  public TrackerProperties.Source settings(String code) {
    return properties.source(code);
  }
}
