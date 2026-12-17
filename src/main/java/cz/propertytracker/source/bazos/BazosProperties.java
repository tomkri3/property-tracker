package cz.propertytracker.source.bazos;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * bazos-only settings ({@code config/sources/bazos.yml}); the common ones ({@code base-url}, {@code
 * request-cap}, {@code max-pages}, {@code schedule}) are in {@code TrackerProperties}.
 *
 * @param newestMaxPages most list pages per partition of a NEWEST run (TOP block plus newest
 *     pages); a safety net for an empty database, where nothing is "known" yet. The general {@code
 *     max-pages} applies to both modes.
 */
@ConfigurationProperties("tracker.sources.bazos")
public record BazosProperties(
    @DefaultValue("" + BazosAdapter.DEFAULT_NEWEST_MAX_PAGES) int newestMaxPages) {

  public BazosProperties {
    if (newestMaxPages < 1) {
      throw new IllegalArgumentException("tracker.sources.bazos.newest-max-pages must be >= 1");
    }
  }
}
