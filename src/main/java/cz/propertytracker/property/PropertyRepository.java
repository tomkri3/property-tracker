package cz.propertytracker.property;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

/** Reads listings for the matcher and writes its results (properties, matches, relists). */
@Repository
class PropertyRepository {

  /** {@code pg_advisory_xact_lock} key of the matcher ("PROP"): one matching run at a time. */
  static final long LOCK_KEY = 0x50524F50L;

  /** A source name no listing has, so that {@code in (:approx)} is never empty. */
  private static final String NO_SOURCE = "";

  private final NamedParameterJdbcTemplate jdbc;

  PropertyRepository(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Waits for the matcher lock; released at the end of the transaction. */
  void lock() {
    jdbc.getJdbcTemplate()
        .queryForObject("select pg_advisory_xact_lock(?)", Object.class, LOCK_KEY);
  }

  /**
   * Yields to crawls: a statement waiting longer than this for a row lock fails (this transaction).
   */
  void setLockTimeout(java.time.Duration timeout) {
    jdbc.getJdbcTemplate().execute("set local lock_timeout = " + Math.max(1, timeout.toMillis()));
  }

  /**
   * Runs still in progress: crawl, detail (re-fetch) and watchlist runs are rows of {@code
   * crawl_run} with status RUNNING until they finish. The caller of the matching hook has finished
   * its own run before it asks.
   */
  int activeRuns() {
    Integer n =
        jdbc.getJdbcTemplate()
            .queryForObject(
                "select count(*) from crawl_run where status = 'RUNNING'", Integer.class);
    return n == null ? 0 : n;
  }

  /** Every listing, with the matcher's stored state. */
  List<MatchListing> listings(PropertyMatchingProperties p) {
    return jdbc.query(
        """
        select l.id, l.source, l.title, l.locality_text, l.external_id, l.sold_before_tracking, l.property_type, l.status, l.disposition, l.usable_area_m2,
          l.land_area_m2, l.floor_np, l.city, ST_Y(l.location::geometry) as lat,
          ST_X(l.location::geometry) as lon, l.agency_ref, l.agency_name, l.price_czk,
          l.price_on_request, l.first_seen_at, l.removed_at, l.source_created_at,
          l.last_detail_status, l.property_id, l.relisted_at, l.relisted_as_listing_id,
          case when pm.property_id = l.property_id then pm.input_hash end as input_hash,
          min(l.first_seen_at) over (partition by l.source) as source_start
        from listing l
        left join property_match pm on pm.listing_id = l.id
        order by l.id
        """,
        (rs, n) -> row(rs, p));
  }

  private static MatchListing row(ResultSet rs, PropertyMatchingProperties p) throws SQLException {
    String source = rs.getString("source");
    Instant firstSeen = instant(rs, "first_seen_at");
    Instant created = instant(rs, "source_created_at");
    // a listing of the source's first crawl was already there, unless the portal dates it earlier
    boolean known =
        (created != null && !created.isAfter(firstSeen))
            || firstSeen.isAfter(instant(rs, "source_start").plus(p.initialCrawlPeriod()));
    return MatchListing.builder(rs.getLong("id"))
        .source(source)
        .type(rs.getString("property_type"))
        .status(rs.getString("status"))
        .disposition(rs.getString("disposition"))
        .usableArea(rs.getBigDecimal("usable_area_m2"))
        .landArea(rs.getBigDecimal("land_area_m2"))
        .floorNp(rs.getObject("floor_np", Integer.class))
        .city(rs.getString("city"))
        .location(rs.getObject("lat", Double.class), rs.getObject("lon", Double.class))
        .approximateLocation(p.approximate(source))
        .agencyRef(agencyRef(source, rs))
        .agencyName(agencyName(source, rs))
        .soldBeforeTracking(rs.getBoolean("sold_before_tracking"))
        .titleAndLocality(rs.getString("title"), rs.getString("locality_text"))
        .price(rs.getObject("price_czk", Long.class), rs.getBoolean("price_on_request"))
        .firstSeenAt(firstSeen)
        .removedAt(instant(rs, "removed_at"))
        .sourceCreatedAt(created)
        .lastDetailStatus(rs.getString("last_detail_status"))
        .appearanceKnown(known)
        .stored(
            rs.getObject("property_id", Long.class),
            instant(rs, "relisted_at"),
            rs.getObject("relisted_as_listing_id", Long.class),
            rs.getString("input_hash"))
        .build();
  }

  /** idnes relays a bezrealitky ad with its bezrealitky id as reference; so is the ad here. */
  static final String BEZREALITKY = "bezrealitky";

  /** The name idnes shows for the relayed ads (compares equal after {@link AgencyKeys}). */
  static final String BEZREALITKY_AGENCY = "Bezrealitky s.r.o.";

  private static String agencyRef(String source, ResultSet rs) throws SQLException {
    return BEZREALITKY.equals(source) ? rs.getString("external_id") : rs.getString("agency_ref");
  }

  private static String agencyName(String source, ResultSet rs) throws SQLException {
    return BEZREALITKY.equals(source) ? BEZREALITKY_AGENCY : rs.getString("agency_name");
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
  }

  /**
   * Rule-2 candidates: pairs of flats or houses (plots: land areas within 1% and {@code
   * LAND_RADIUS_M}) of the same type whose usable areas are within the tolerance and whose
   * locations are within the radius that applies (geography {@code ST_DWithin}, GiST index {@code
   * listing_location_gix}): {@code precise-radius-m} for two exact locations, {@code
   * approximate-radius-m} when one source is approximate. Both directions, with the geography
   * distance in metres.
   */
  Map<Long, Map<Long, Double>> spatialPairs(PropertyMatchingProperties p) {
    List<String> approx = new ArrayList<>(p.approximateGpsSources());
    approx.add(NO_SOURCE);
    MapSqlParameterSource params =
        new MapSqlParameterSource()
            .addValue("approx", approx)
            .addValue("precise", p.preciseRadiusM())
            .addValue("approxRadius", p.approximateRadiusM())
            .addValue("tolM2", p.areaToleranceM2())
            .addValue("tolPct", p.areaTolerancePct());
    String sizes =
        """
          and a.property_type in ('FLAT', 'HOUSE')
          and a.usable_area_m2 is not null and b.usable_area_m2 is not null
          and abs(a.usable_area_m2 - b.usable_area_m2)
              <= greatest(cast(:tolM2 as numeric),
                          cast(:tolPct as numeric) / 100 * greatest(a.usable_area_m2, b.usable_area_m2))
        """;
    Map<Long, Map<Long, Double>> out = new HashMap<>();
    jdbc.query(
        """
        select a.id as a_id, b.id as b_id, ST_Distance(a.location, b.location) as d
        from listing a
        join listing b on b.id > a.id and b.property_type = a.property_type
          and ST_DWithin(a.location, b.location, cast(:landRadius as double precision))
        where a.location is not null
          and a.property_type = 'LAND'
          and a.source not in (:approx) and b.source not in (:approx)
          and a.last_detail_status is distinct from 'NOT_SALE'
          and b.last_detail_status is distinct from 'NOT_SALE'
          and a.land_area_m2 > 0 and b.land_area_m2 > 0
          and abs(a.land_area_m2 - b.land_area_m2)
              <= cast(:landTolPct as numeric) / 100 * greatest(a.land_area_m2, b.land_area_m2)
        """,
        params
            .addValue("landRadius", MatchRules.LAND_RADIUS_M)
            .addValue("landTolPct", MatchRules.LAND_AREA_TOLERANCE_PCT),
        rs -> {
          put(out, rs.getLong("a_id"), rs.getLong("b_id"), rs.getDouble("d"));
        });
    jdbc.query(
        """
        select a.id as a_id, b.id as b_id, ST_Distance(a.location, b.location) as d
        from listing a
        join listing b on b.id > a.id and b.property_type = a.property_type
          and ST_DWithin(a.location, b.location, cast(:precise as double precision))
        where a.location is not null
          and a.source not in (:approx) and b.source not in (:approx)
        """
            + sizes,
        params,
        rs -> {
          put(out, rs.getLong("a_id"), rs.getLong("b_id"), rs.getDouble("d"));
        });
    jdbc.query(
        """
        select a.id as a_id, b.id as b_id, ST_Distance(a.location, b.location) as d
        from listing a
        join listing b on b.id <> a.id and b.property_type = a.property_type
          and ST_DWithin(a.location, b.location, cast(:approxRadius as double precision))
        where a.location is not null
          and a.source in (:approx)
        """
            + sizes,
        params,
        rs -> {
          put(out, rs.getLong("a_id"), rs.getLong("b_id"), rs.getDouble("d"));
        });
    return out;
  }

  private static void put(Map<Long, Map<Long, Double>> out, long a, long b, double d) {
    out.computeIfAbsent(a, k -> new HashMap<>()).put(b, d);
    out.computeIfAbsent(b, k -> new HashMap<>()).put(a, d);
  }

  /** Inserts {@code n} properties; their ids in ascending order. */
  List<Long> createProperties(int n, Instant now) {
    if (n == 0) {
      return List.of();
    }
    return jdbc
        .queryForList(
            """
            insert into property (created_at, updated_at)
            select :now, :now from generate_series(1, :n)
            returning id
            """,
            new MapSqlParameterSource().addValue("now", ts(now)).addValue("n", n),
            Long.class)
        .stream()
        .sorted()
        .toList();
  }

  /** Sets {@code listing.property_id}; the number of rows changed. */
  int setProperties(Map<Long, Long> propertyByListing) {
    List<SqlParameterSource> batch = new ArrayList<>();
    propertyByListing.forEach((listing, property) ->
        batch.add(
            new MapSqlParameterSource()
                .addValue("id", listing)
                .addValue("pid", property, Types.BIGINT)));
    return sum(
        jdbc.batchUpdate(
            "update listing set property_id = :pid where id = :id"
                + " and property_id is distinct from :pid",
            batch.toArray(SqlParameterSource[]::new)));
  }

  /** A {@code property_match} row to write. */
  record MatchRow(
      long listingId,
      long propertyId,
      MatchRule rule,
      double confidence,
      String evidenceJson,
      String inputHash,
      boolean approximateLocation) {}

  /** Inserts or updates the rows; a row whose values are unchanged keeps its matched_at. */
  int upsertMatches(Collection<MatchRow> rows, Instant now) {
    List<SqlParameterSource> batch = new ArrayList<>();
    for (MatchRow r : rows) {
      batch.add(
          new MapSqlParameterSource()
              .addValue("listingId", r.listingId())
              .addValue("propertyId", r.propertyId())
              .addValue("rule", r.rule().name())
              .addValue("confidence", MatchRule.stored(r.confidence()), Types.NUMERIC)
              .addValue("evidence", r.evidenceJson())
              .addValue("now", ts(now))
              .addValue("hash", r.inputHash())
              .addValue("approx", r.approximateLocation()));
    }
    return sum(
        jdbc.batchUpdate(
            """
            insert into property_match (listing_id, property_id, rule, confidence, evidence,
              matched_at, input_hash, approximate_location)
            values (:listingId, :propertyId, :rule, :confidence, cast(:evidence as jsonb), :now,
              :hash, :approx)
            on conflict (listing_id) do update set
              property_id = excluded.property_id, rule = excluded.rule,
              confidence = excluded.confidence, evidence = excluded.evidence,
              matched_at = excluded.matched_at, input_hash = excluded.input_hash,
              approximate_location = excluded.approximate_location
            where (property_match.property_id, property_match.rule, property_match.confidence,
                   property_match.evidence, property_match.input_hash,
                   property_match.approximate_location)
                  is distinct from
                  (excluded.property_id, excluded.rule, excluded.confidence, excluded.evidence,
                   excluded.input_hash, excluded.approximate_location)
            """,
            batch.toArray(SqlParameterSource[]::new)));
  }

  /** Writes relist values (null, null = not relisted). */
  int setRelists(Map<Long, RelistDetector.Relist> relists) {
    List<SqlParameterSource> batch = new ArrayList<>();
    relists.forEach((listing, r) ->
        batch.add(
            new MapSqlParameterSource()
                .addValue("id", listing)
                .addValue("at", ts(r.relistedAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .addValue("as", r.relistedAsListingId(), Types.BIGINT)));
    return sum(
        jdbc.batchUpdate(
            """
            update listing set relisted_at = :at, relisted_as_listing_id = :as
            where id = :id
              and (relisted_at, relisted_as_listing_id) is distinct from (:at, :as)
            """,
            batch.toArray(SqlParameterSource[]::new)));
  }

  /** Sets {@code updated_at} of the given properties. */
  void touch(Collection<Long> propertyIds, Instant now) {
    if (propertyIds.isEmpty()) {
      return;
    }
    jdbc.update(
        "update property set updated_at = :now where id in (:ids)",
        new MapSqlParameterSource()
            .addValue("now", ts(now))
            .addValue("ids", List.copyOf(propertyIds)));
  }

  /** Deletes properties no listing points at; how many. */
  int deleteEmpty() {
    return jdbc.update(
        "delete from property p where not exists (select 1 from listing l where l.property_id = p.id)",
        new MapSqlParameterSource());
  }

  private static OffsetDateTime ts(Instant i) {
    return i == null ? null : i.atOffset(java.time.ZoneOffset.UTC);
  }

  private static int sum(int[] counts) {
    int n = 0;
    for (int c : counts) {
      if (c > 0) {
        n += c;
      }
    }
    return n;
  }
}
