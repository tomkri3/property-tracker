package cz.propertytracker.crawl;

import cz.propertytracker.config.TrackerProperties;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * Refuses to start when a configured cron would fire more than once within 24 hours (the daily
 * schedule runs every job once a day). It sees the final values, so {@code .env} overrides ({@code
 * CRAWL_CRON}, {@code CRAWL_DAILY_CRON}, {@code WATCHLIST_REFRESH_CRON}) are covered, and so are
 * the per-source schedule entries.
 *
 * <p>The gap between two firings may be 23 h on the daylight-saving day, so the limit is 23 hours.
 */
@Component
public class ScheduleGuard {

  /** The shortest gap allowed between two firings of one cron (a DST day makes 24 h into 23 h). */
  static final Duration MIN_GAP = Duration.ofHours(23);

  private static final int FIRINGS_CHECKED = 400;

  public ScheduleGuard(TrackerProperties properties) {
    check(properties);
  }

  /**
   * @throws IllegalStateException naming the setting, if a cron is invalid or fires too often
   */
  static void check(TrackerProperties properties) {
    TrackerProperties.Crawl crawl = properties.crawl();
    ZoneId zone = crawl == null || crawl.zone() == null ? ZoneId.of("Europe/Prague") : crawl.zone();
    Map<String, String> crons = new LinkedHashMap<>();
    if (crawl != null) {
      crons.put("tracker.crawl.cron (CRAWL_CRON)", crawl.cron());
      crons.put("tracker.crawl.daily-cron (CRAWL_DAILY_CRON)", crawl.dailyCron());
    }
    if (properties.watchlist() != null) {
      crons.put(
          "tracker.watchlist.refresh-cron (WATCHLIST_REFRESH_CRON)",
          properties.watchlist().refreshCron());
    }
    if (properties.sources() != null) {
      properties
          .sources()
          .forEach((code, source) -> {
            int i = 0;
            for (TrackerProperties.Schedule entry : source.schedule()) {
              crons.put("tracker.sources." + code + ".schedule[" + i++ + "]", entry.cron());
            }
          });
    }
    crons.forEach((name, cron) -> checkOne(name, cron, zone));
  }

  private static void checkOne(String name, String cron, ZoneId zone) {
    if (cron == null || cron.isBlank()) {
      return;
    }
    CronExpression expression;
    try {
      expression = CronExpression.parse(cron);
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException(
          "Invalid cron in " + name + ": \"" + cron + "\" (" + e.getMessage() + ")", e);
    }
    ZonedDateTime previous = expression.next(ZonedDateTime.now(zone));
    for (int i = 0; i < FIRINGS_CHECKED && previous != null; i++) {
      ZonedDateTime next = expression.next(previous);
      if (next == null) {
        return;
      }
      if (Duration.between(previous, next).compareTo(MIN_GAP) < 0) {
        throw new IllegalStateException(
            "Cron in "
                + name
                + " fires more than once within 24 hours (\""
                + cron
                + "\": "
                + previous
                + " and "
                + next
                + "). Every crawl job must run once a day; fix the setting.");
      }
      previous = next;
    }
  }
}
