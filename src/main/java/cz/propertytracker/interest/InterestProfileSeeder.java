package cz.propertytracker.interest;

import cz.propertytracker.config.TrackerProperties;
import java.sql.Types;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes the interest filter ({@code INTEREST_*}, docs/PLAN.md §7a) to {@code interest_profile} on
 * every startup: the FLAT and HOUSE rows are upserted from the configuration, so {@code
 * v_interest_listings} and the dashboards follow {@code .env}. An empty value means no limit (null,
 * or an empty list). An invalid disposition, okres or limit fails the startup with a message that
 * names the key.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class InterestProfileSeeder implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(InterestProfileSeeder.class);

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final TrackerProperties properties;

  public InterestProfileSeeder(
      JdbcClient jdbc, TransactionTemplate tx, TrackerProperties properties) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.properties = properties;
  }

  @Override
  public void run(ApplicationArguments args) {
    seed();
  }

  /** Upserts both profiles from the configuration and returns them. */
  public List<InterestProfile> seed() {
    List<InterestProfile> profiles = InterestProfile.fromConfig(properties.interest());
    tx.executeWithoutResult(status -> profiles.forEach(this::upsert));
    profiles.forEach(p ->
        log.info(
            "interest profile type={} minPriceCzk={} maxPriceCzk={} minAreaM2={} minLandM2={} dispositions={}"
                + " districts={} topFloorOnly={} includeUnknownFloor={}",
            p.propertyType(),
            p.minPriceCzk(),
            p.maxPriceCzk(),
            p.minAreaM2(),
            p.minLandM2(),
            p.dispositions(),
            p.districts(),
            p.topFloorOnly(),
            p.includeUnknownFloor()));
    return profiles;
  }

  private void upsert(InterestProfile p) {
    MapSqlParameterSource params = new MapSqlParameterSource();
    params.addValue("type", p.propertyType().name(), Types.VARCHAR);
    params.addValue("minPrice", p.minPriceCzk(), Types.BIGINT);
    params.addValue("maxPrice", p.maxPriceCzk(), Types.BIGINT);
    params.addValue("minArea", p.minAreaM2(), Types.NUMERIC);
    params.addValue("minLand", p.minLandM2(), Types.NUMERIC);
    params.addValue("dispositions", new SqlArrayValue("text", p.dispositions().toArray()));
    params.addValue("districts", new SqlArrayValue("text", p.districts().toArray()));
    params.addValue("topFloorOnly", p.topFloorOnly(), Types.BOOLEAN);
    params.addValue("includeUnknownFloor", p.includeUnknownFloor(), Types.BOOLEAN);
    jdbc.sql(
            """
            insert into interest_profile (property_type, min_price_czk, max_price_czk, min_area_m2, min_land_m2,
              dispositions, districts, top_floor_only, include_unknown_floor)
            values (:type, :minPrice, :maxPrice, :minArea, :minLand, :dispositions, :districts,
              :topFloorOnly, :includeUnknownFloor)
            on conflict (property_type) do update set
              min_price_czk = excluded.min_price_czk,
              max_price_czk = excluded.max_price_czk,
              min_area_m2 = excluded.min_area_m2,
              min_land_m2 = excluded.min_land_m2,
              dispositions = excluded.dispositions,
              districts = excluded.districts,
              top_floor_only = excluded.top_floor_only,
              include_unknown_floor = excluded.include_unknown_floor
            """)
        .paramSource(params)
        .update();
  }
}
