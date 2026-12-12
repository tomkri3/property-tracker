package cz.propertytracker.bargain;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Writes the bargain thresholds ({@code BARGAIN_*}) to the one row of {@code bargain_profile} on
 * every startup, so {@code v_bargain}, the web pages, the MCP tool and Metabase follow {@code
 * .env}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class BargainProfileSeeder implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(BargainProfileSeeder.class);

  private final JdbcClient jdbc;
  private final BargainProperties properties;

  public BargainProfileSeeder(JdbcClient jdbc, BargainProperties properties) {
    this.jdbc = jdbc;
    this.properties = properties;
  }

  @Override
  public void run(ApplicationArguments args) {
    seed();
  }

  /** Upserts the profile from the configuration. */
  public void seed() {
    jdbc.sql(
            """
            insert into bargain_profile (id, below_median_pct, min_comparables, price_drop_pct,
              house_min_price_czk)
            values (true, :median, :min, :drop, :houseMin)
            on conflict (id) do update set
              below_median_pct = excluded.below_median_pct,
              min_comparables = excluded.min_comparables,
              price_drop_pct = excluded.price_drop_pct,
              house_min_price_czk = excluded.house_min_price_czk
            """)
        .param("median", properties.belowMedianPct())
        .param("min", properties.minComparables())
        .param("drop", properties.priceDropPct())
        .param("houseMin", properties.houseMinPriceCzk())
        .update();
    log.info(
        "bargain profile belowMedianPct={} minComparables={} priceDropPct={} houseMinPriceCzk={}",
        properties.belowMedianPct(),
        properties.minComparables(),
        properties.priceDropPct(),
        properties.houseMinPriceCzk());
  }
}
