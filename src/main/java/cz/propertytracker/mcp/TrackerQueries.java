package cz.propertytracker.mcp;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Read-only SQL of the MCP tools, over the frozen views: {@code v_watchlist}, {@code
 * v_interest_listings}, {@code v_rpt_listings} and P2-A's {@code v_property} (columns frozen in
 * docs/PHASE2.md). No personal data leaves: no locality text, coordinates, seller or agency, price
 * note or description.
 */
@Repository
class TrackerQueries {

  /** Most rows {@link #search} returns. */
  static final int MAX_LIMIT = 50;

  /** Largest {@code offset} of {@link #search}: deeper than this, narrow the filters. */
  static final int MAX_OFFSET = 5000;

  /** Columns of a listing as the tools show it ({@code v_interest_listings} and {@code v_rpt}). */
  private static final String SEARCH_COLUMNS =
      """
      listing_id, property_id, source, url, title, property_type, property_subtype, disposition,
      usable_area_m2, land_area_m2, city, district, price_czk, price_on_request, price_per_m2,
      first_price_czk,
      round(100.0 * (price_czk - first_price_czk) / nullif(first_price_czk, 0), 1)
        as price_change_pct,
      top_floor, floor_np, floors_total, status, first_seen_at, heating, insulation,
      reconstructed, reconstruction_year, building_condition, energy_class
      """;

  /** Columns of one listing in detail ({@code v_rpt_listings}). */
  private static final String LISTING_COLUMNS =
      """
      r.listing_id, r.source, r.url, r.title, r.property_type, r.property_subtype, r.disposition,
      r.usable_area_m2, r.land_area_m2, r.floor_np, r.floors_total, r.top_floor, r.city,
      r.district, r.price_czk, r.price_on_request, r.price_per_m2, r.first_price_czk,
      round(100.0 * (r.price_czk - r.first_price_czk) / nullif(r.first_price_czk, 0), 1)
        as price_change_pct,
      r.status, r.reserved, r.removed_at, r.removal_evidence, r.last_detail_status,
      r.first_seen_at, r.last_seen_at, r.days_on_market, r.heating, r.heating_raw, r.insulation,
      r.reconstructed, r.reconstruction_year, r.building_condition, r.energy_class,
      r.sold_before_tracking
      """;

  /** Columns of {@code v_watchlist} the tools show. */
  private static final String WATCHLIST_COLUMNS =
      """
      listing_id, source, url, title, property_type, disposition, usable_area_m2, land_area_m2,
      city, district, price_czk, price_on_request, price_per_m2, first_price_czk,
      price_change_pct, top_floor, status, removed_at, removal_evidence, last_detail_status,
      price_points, added_at, added_via, last_checked_at, flags, heating, insulation,
      reconstructed, reconstruction_year, building_condition, energy_class
      """;

  /**
   * Frozen {@code v_property} columns (docs/PHASE2.md) the tools show; {@code lat} and {@code lon}
   * are left out.
   */
  static final List<String> PROPERTY_COLUMNS =
      List.of(
          "property_id",
          "property_type",
          "disposition",
          "usable_area_m2",
          "land_area_m2",
          "city",
          "district",
          "listing_count",
          "active_listing_count",
          "sources",
          "best_price_czk",
          "max_price_czk",
          "price_on_request",
          "first_seen_at",
          "last_seen_at",
          "status",
          "top_floor",
          "heating",
          "insulation",
          "reconstructed",
          "reconstruction_year",
          "energy_class",
          "match_confidence",
          "relisted");

  private static final String FOLD_FROM = "ÁÄČĎÉĚËÍĹĽŇÓÖÔŔŘŠŤÚŮÜÝŽáäčďéěëíĺľňóöôŕřšťúůüýž";
  private static final String FOLD_TO = "AACDEEEILLNOOORRSTUUUYZaacdeeeillnooorrstuuuyz";

  /** Filters of {@link #search}; null = no filter. */
  record Search(
      String propertyType,
      Long minPrice,
      Long maxPrice,
      String districtOrCity,
      List<String> dispositions,
      Boolean topFloor,
      String heating,
      String insulation,
      String reconstructed,
      boolean allActive,
      int limit,
      int offset) {}

  /**
   * A page of {@link #search}: {@code total} rows match, {@code listings} are the {@code limit}
   * rows from {@code offset}.
   */
  record Page(String view, long total, int offset, List<Map<String, Object>> listings) {}

  /** Filters of {@link #bargains}; null = no filter. */
  record BargainSearch(
      String propertyType,
      String kind,
      String districtOrCity,
      List<String> dispositions,
      Long maxPrice,
      boolean all,
      boolean includeFlagged,
      int limit,
      int offset) {}

  /** Columns of {@code v_bargain} the tool shows. */
  private static final String BARGAIN_COLUMNS =
      """
      property_id, property_type, disposition, usable_area_m2, land_area_m2, city, district,
      price_czk, price_per_m2, median_price_per_m2, discount_pct, comparable_count, comparable_scope,
      below_median, peak_price_czk, drop_pct, drop_since, price_drop, bargain_kind, bargain_score,
      in_interest, comparable_class, flags, renovation
      """;

  private final JdbcClient jdbc;

  TrackerQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Every actively watched listing, newest watch first. */
  List<Map<String, Object>> watchlist() {
    return jdbc.sql(
            "select "
                + WATCHLIST_COLUMNS
                + " from v_watchlist order by added_at desc, listing_id desc")
        .query(CompactRows.INSTANCE)
        .list();
  }

  /** One actively watched listing. */
  Optional<Map<String, Object>> watched(long listingId) {
    return jdbc.sql("select " + WATCHLIST_COLUMNS + " from v_watchlist where listing_id = :id")
        .param("id", listingId)
        .query(CompactRows.INSTANCE)
        .optional();
  }

  /**
   * Listings of {@code v_interest_listings}, or with {@code allActive} every ACTIVE or MISSING
   * listing of {@code v_rpt_listings} (pages that are no sale left out); cheapest first.
   */
  Page search(Search s) {
    String view = s.allActive() ? "v_rpt_listings" : "v_interest_listings";
    List<String> where = new ArrayList<>();
    MapSqlParameterSource p = new MapSqlParameterSource();
    if (s.allActive()) {
      where.add("status in ('ACTIVE', 'MISSING')");
      where.add("coalesce(last_detail_status, '') <> 'NOT_SALE'");
    }
    if (s.propertyType() != null) {
      where.add("property_type = :type");
      p.addValue("type", s.propertyType());
    }
    if (s.minPrice() != null) {
      where.add("price_czk >= :minPrice");
      p.addValue("minPrice", s.minPrice());
    }
    if (s.maxPrice() != null) {
      where.add("price_czk <= :maxPrice");
      p.addValue("maxPrice", s.maxPrice());
    }
    if (s.districtOrCity() != null) {
      where.add(
          "lower(translate(concat_ws(' ', city, district), '"
              + FOLD_FROM
              + "', '"
              + FOLD_TO
              + "')) like :place escape '\\'");
      p.addValue("place", "%" + likeEscape(fold(s.districtOrCity())) + "%");
    }
    if (s.dispositions() != null && !s.dispositions().isEmpty()) {
      where.add("lower(disposition) in (:dispositions)");
      p.addValue(
          "dispositions", s.dispositions().stream().map(d -> d.toLowerCase(Locale.ROOT)).toList());
    }
    if (s.topFloor() != null) {
      where.add("top_floor = :topFloor");
      p.addValue("topFloor", s.topFloor() ? "YES" : "NO");
    }
    if (s.heating() != null) {
      where.add("cast(:heating as text) = any(heating)");
      p.addValue("heating", s.heating());
    }
    answer(where, p, "insulation", s.insulation());
    answer(where, p, "reconstructed", s.reconstructed());
    String sql =
        "select "
            + SEARCH_COLUMNS
            + ", count(*) over () as total_rows from "
            + view
            + (where.isEmpty() ? "" : " where " + String.join(" and ", where))
            + " order by price_czk asc nulls last, listing_id limit :limit offset :offset";
    int offset = Math.clamp(s.offset(), 0, MAX_OFFSET);
    p.addValue("limit", Math.clamp(s.limit(), 1, MAX_LIMIT));
    p.addValue("offset", offset);
    List<Map<String, Object>> rows =
        jdbc.sql(sql).paramSource(p).query(CompactRows.INSTANCE).list();
    long total;
    if (rows.isEmpty()) {
      // past the last row the window function has no row to read the total from
      total = offset == 0 ? 0 : count(view, where, p);
    } else {
      total = ((Number) rows.getFirst().get("total_rows")).longValue();
    }
    rows.forEach(r -> r.remove("total_rows"));
    return new Page(view, total, offset, rows);
  }

  /**
   * Bargains of {@code v_bargain} (R__70), biggest discount first: the interest set, or with {@code
   * all} every active property.
   */
  Page bargains(BargainSearch s) {
    List<String> where = new ArrayList<>();
    MapSqlParameterSource p = new MapSqlParameterSource();
    if (!s.all()) {
      where.add("in_interest");
    }
    if (!s.includeFlagged()) {
      where.add("not flagged");
    }
    if (s.propertyType() != null) {
      where.add("property_type = :type");
      p.addValue("type", s.propertyType());
    }
    if ("BELOW_MEDIAN".equals(s.kind())) {
      where.add("below_median");
    } else if ("PRICE_DROP".equals(s.kind())) {
      where.add("price_drop");
    }
    if (s.maxPrice() != null) {
      where.add("price_czk <= :maxPrice");
      p.addValue("maxPrice", s.maxPrice());
    }
    if (s.districtOrCity() != null) {
      where.add(
          "lower(translate(concat_ws(' ', city, district), '"
              + FOLD_FROM
              + "', '"
              + FOLD_TO
              + "')) like :place escape '\\'");
      p.addValue("place", "%" + likeEscape(fold(s.districtOrCity())) + "%");
    }
    if (s.dispositions() != null && !s.dispositions().isEmpty()) {
      where.add("lower(disposition) in (:dispositions)");
      p.addValue(
          "dispositions", s.dispositions().stream().map(d -> d.toLowerCase(Locale.ROOT)).toList());
    }
    int offset = Math.clamp(s.offset(), 0, MAX_OFFSET);
    p.addValue("limit", Math.clamp(s.limit(), 1, MAX_LIMIT));
    p.addValue("offset", offset);
    String sql =
        "select "
            + BARGAIN_COLUMNS
            + ", count(*) over () as total_rows from v_bargain"
            + (where.isEmpty() ? "" : " where " + String.join(" and ", where))
            + " order by bargain_score desc nulls last, property_id limit :limit offset :offset";
    List<Map<String, Object>> rows =
        jdbc.sql(sql).paramSource(p).query(CompactRows.INSTANCE).list();
    long total;
    if (rows.isEmpty()) {
      total = offset == 0 ? 0 : count("v_bargain", where, p);
    } else {
      total = ((Number) rows.getFirst().get("total_rows")).longValue();
    }
    rows.forEach(r -> r.remove("total_rows"));
    return new Page("v_bargain", total, offset, rows);
  }

  private long count(String view, List<String> where, MapSqlParameterSource p) {
    return jdbc.sql(
            "select count(*) from "
                + view
                + (where.isEmpty() ? "" : " where " + String.join(" and ", where)))
        .paramSource(p)
        .query(Long.class)
        .single();
  }

  private static void answer(
      List<String> where, MapSqlParameterSource p, String column, String value) {
    if (value == null) {
      return;
    }
    if ("UNKNOWN".equals(value)) {
      where.add("coalesce(" + column + ", 'UNKNOWN') = 'UNKNOWN'");
    } else {
      where.add(column + " = :" + column);
      p.addValue(column, value);
    }
  }

  /** One listing of {@code v_rpt_listings} (any status). */
  Optional<Map<String, Object>> listing(long listingId) {
    return jdbc.sql("select " + LISTING_COLUMNS + " from v_rpt_listings r where r.listing_id = :id")
        .param("id", listingId)
        .query(CompactRows.INSTANCE)
        .optional();
  }

  /** Every {@code listing_price} row of these listings, oldest first, by listing id. */
  Map<Long, List<Map<String, Object>>> priceHistory(List<Long> listingIds) {
    Map<Long, List<Map<String, Object>>> byListing = new LinkedHashMap<>();
    if (listingIds.isEmpty()) {
      return byListing;
    }
    listingIds.forEach(id -> byListing.put(id, new ArrayList<>()));
    jdbc.sql(
            """
            select listing_id, observed_at, price_czk, price_on_request from listing_price
            where listing_id in (:ids) order by listing_id, observed_at
            """)
        .param("ids", listingIds)
        .query(CompactRows.INSTANCE)
        .list()
        .forEach(row -> {
          long id = ((Number) row.remove("listing_id")).longValue();
          byListing.get(id).add(row);
        });
    return byListing;
  }

  /**
   * True once property matching (P2-A) is in the schema: the view {@code v_property} and the column
   * {@code listing.property_id}.
   */
  boolean propertiesAvailable() {
    return Boolean.TRUE.equals(
        jdbc.sql(
                """
                select to_regclass('v_property') is not null
                   and exists (select 1 from information_schema.columns
                               where table_schema = current_schema() and table_name = 'listing'
                                 and column_name = 'property_id')
                """)
            .query(Boolean.class)
            .single());
  }

  /** {@code listing.property_id} of a listing (only when {@link #propertiesAvailable}). */
  Optional<Long> propertyIdOf(long listingId) {
    return jdbc.sql("select property_id from listing where id = :id and property_id is not null")
        .param("id", listingId)
        .query(Long.class)
        .optional();
  }

  /** One row of {@code v_property} (only when {@link #propertiesAvailable}). */
  Optional<Map<String, Object>> property(long propertyId) {
    return jdbc.sql(
            "select "
                + String.join(", ", PROPERTY_COLUMNS)
                + " from v_property where property_id = :id")
        .param("id", propertyId)
        .query(CompactRows.INSTANCE)
        .optional();
  }

  /** The listings of a property, active first (only when {@link #propertiesAvailable}). */
  List<Map<String, Object>> listingsOfProperty(long propertyId) {
    return jdbc.sql(
            "select "
                + LISTING_COLUMNS
                + """
                 from v_rpt_listings r join listing l on l.id = r.listing_id
                where l.property_id = :id
                order by (r.status in ('ACTIVE', 'MISSING')) desc, r.first_seen_at, r.listing_id
                """)
        .param("id", propertyId)
        .query(CompactRows.INSTANCE)
        .list();
  }

  /** Lower case without diacritics, as the SQL {@code translate} above folds the stored text. */
  static String fold(String text) {
    String decomposed = Normalizer.normalize(text.strip(), Normalizer.Form.NFD);
    return decomposed.replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
  }

  private static String likeEscape(String s) {
    return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }
}
