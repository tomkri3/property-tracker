package cz.propertytracker.web;

import cz.propertytracker.watchlist.WatchedListing.PricePoint;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Read-only SQL of the properties pages. Reads the frozen views of P2-A ({@code v_property}, {@code
 * v_interest_properties}; PHASE2.md) and {@code listing.property_id}; every user value is a bind
 * parameter, every SQL fragment comes from a fixed list.
 */
@Repository
public class PropertyQueries {

  /** The frozen columns, in order, plus the derived ones. */
  static final String SELECT =
      """
      select v.property_id, v.property_type, v.disposition, v.usable_area_m2, v.land_area_m2,
        v.city, v.district, v.lat, v.lon, v.listing_count, v.active_listing_count, v.sources,
        v.best_price_czk, v.max_price_czk, v.price_on_request, v.first_seen_at, v.last_seen_at,
        v.status, v.top_floor, v.heating, v.insulation, v.reconstructed, v.reconstruction_year,
        v.energy_class, v.match_confidence, v.relisted,
        case when v.best_price_czk is not null and v.property_type = 'LAND' and v.land_area_m2 > 0
             then round(v.best_price_czk / v.land_area_m2)
             when v.best_price_czk is not null and v.property_type <> 'LAND' and v.usable_area_m2 > 0
             then round(v.best_price_czk / v.usable_area_m2) end as price_per_m2,
        pk.peak_price_czk,
        pk.drop_pct
      """;

  /**
   * The biggest price drop of any <em>active</em> listing of the property, measured on the
   * listing's own price history: {@code (own peak - own current) / own peak}. A price difference
   * between two sites, or a removed listing's old price, is no drop. {@code peak_price_czk} is the
   * own peak of the listing with the biggest drop; both are null without a drop.
   */
  static final String PEAK =
      """
      left join lateral (
        select o.peak as peak_price_czk,
               round(100.0 * (o.peak - l.price_czk) / o.peak, 1) as drop_pct
        from listing l
        join lateral (
          select max(p.price_czk) as peak from listing_price p where p.listing_id = l.id
        ) o on true
        where l.property_id = v.property_id and l.status in ('ACTIVE', 'MISSING')
          and l.price_czk is not null and o.peak > l.price_czk
        order by (o.peak - l.price_czk)::numeric / o.peak desc, l.id
        limit 1
      ) pk on true
      """;

  static final Map<String, String> ORDER =
      Map.of(
          "newest", "v.first_seen_at desc nulls last, v.property_id desc",
          "ppm", "price_per_m2 asc nulls last, v.property_id",
          "drop", "drop_pct desc nulls last, v.property_id");

  /** Czech and Slovak letters with diacritics and their bare letters, for {@code translate}. */
  static final String ACCENTED = "áäčďéěëíĺľňóôöŕřšťúůüýžÁÄČĎÉĚËÍĹĽŇÓÔÖŔŘŠŤÚŮÜÝŽ";

  static final String PLAIN = "aacdeeeillnooorrstuuuyzAACDEEEILLNOOORRSTUUUYZ";

  private final JdbcClient jdbc;

  public PropertyQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** One page of properties matching {@code f}, with the source links of each. */
  public ResultPage<PropertyRow> search(PropertyFilter f) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    StringBuilder sql = new StringBuilder(SELECT);
    sql.append(", count(*) over () as total\nfrom ")
        .append(f.allProperties() ? "v_property" : "v_interest_properties")
        .append(" v\n")
        .append(PEAK)
        .append("where true\n");
    where(f, sql, p);
    sql.append("order by ").append(ORDER.get(f.sort())).append('\n');
    sql.append("limit :limit offset :offset");
    p.addValue("limit", PropertyFilter.PAGE_SIZE);
    p.addValue("offset", (long) (f.page() - 1) * PropertyFilter.PAGE_SIZE);

    long[] total = {0};
    List<PropertyRow> rows =
        jdbc.sql(sql.toString())
            .paramSource(p)
            .query((rs, n) -> {
              total[0] = rs.getLong("total");
              return map(rs);
            })
            .list();
    if (rows.isEmpty() && f.page() > 1) {
      total[0] = count(f);
    }
    return new ResultPage<>(withLinks(rows), total[0], f.page(), PropertyFilter.PAGE_SIZE);
  }

  /** The number of properties matching {@code f}. */
  long count(PropertyFilter f) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    StringBuilder sql = new StringBuilder("select count(*) from ");
    sql.append(f.allProperties() ? "v_property" : "v_interest_properties")
        .append(" v\n")
        .append(PEAK)
        .append("where true\n");
    where(f, sql, p);
    return jdbc.sql(sql.toString()).paramSource(p).query(Long.class).single();
  }

  /** One property of {@code v_property}, with its source links. */
  public Optional<PropertyRow> find(long propertyId) {
    List<PropertyRow> rows =
        jdbc.sql(SELECT + "from v_property v\n" + PEAK + "where v.property_id = :id")
            .param("id", propertyId)
            .query((rs, n) -> map(rs))
            .list();
    return withLinks(rows).stream().findFirst();
  }

  /** The properties of {@code v_property} with these ids, in the order of {@code ids}. */
  public List<PropertyRow> findAll(List<Long> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    List<PropertyRow> rows =
        jdbc.sql(SELECT + "from v_property v\n" + PEAK + "where v.property_id in (:ids)")
            .param("ids", ids)
            .query((rs, n) -> map(rs))
            .list();
    Map<Long, PropertyRow> byId = new HashMap<>();
    withLinks(rows).forEach(r -> byId.put(r.propertyId(), r));
    return ids.stream().map(byId::get).filter(java.util.Objects::nonNull).toList();
  }

  /**
   * The plot kind of a property: {@code ostatni} if any listing says another kind, else {@code
   * stavebni} if any says building plot, else null (unknown). Meaningful for LAND.
   */
  public String plotKind(long propertyId) {
    return jdbc.sql(
            """
            select case when bool_or(property_subtype = 'ostatni') then 'ostatni'
                        when bool_or(property_subtype = 'stavebni') then 'stavebni' end
            from listing where property_id = :id
            """)
        .param("id", propertyId)
        .query(String.class)
        .optional()
        .orElse(null);
  }

  /** The listings of a property: on the market first, then by price. */
  public List<PropertyListing> listings(long propertyId) {
    return jdbc.sql(
            """
            select l.id, l.source, l.external_id, l.url, l.title, l.status, l.price_czk,
              l.price_on_request, l.first_seen_at, l.last_seen_at, l.removed_at,
              l.removal_evidence, l.reserved, l.sold_before_tracking, l.floor_np,
              l.floors_total, l.top_floor, l.locality_text, l.agency_name, l.relist_count,
              exists (select 1 from watchlist w where w.listing_id = l.id and w.active) as watched
            from listing l
            where l.property_id = :id
            order by case l.status when 'ACTIVE' then 0 when 'MISSING' then 1 else 2 end,
              l.price_czk asc nulls last, l.id
            """)
        .param("id", propertyId)
        .query((rs, n) ->
            new PropertyListing(
                rs.getLong("id"),
                rs.getString("source"),
                rs.getString("external_id"),
                rs.getString("url"),
                rs.getString("title"),
                rs.getString("status"),
                Rows.longOrNull(rs, "price_czk"),
                Rows.flag(rs, "price_on_request"),
                Rows.instant(rs, "first_seen_at"),
                Rows.instant(rs, "last_seen_at"),
                Rows.instant(rs, "removed_at"),
                rs.getString("removal_evidence"),
                Rows.flag(rs, "reserved"),
                Rows.flag(rs, "sold_before_tracking"),
                Rows.intOrNull(rs, "floor_np"),
                Rows.intOrNull(rs, "floors_total"),
                rs.getString("top_floor"),
                rs.getString("locality_text"),
                rs.getString("agency_name"),
                rs.getInt("relist_count"),
                Rows.flag(rs, "watched")))
        .list();
  }

  /** The price history of each listing, oldest first. */
  public Map<Long, List<PricePoint>> priceHistory(Collection<Long> listingIds) {
    Map<Long, List<PricePoint>> history = new LinkedHashMap<>();
    if (listingIds.isEmpty()) {
      return history;
    }
    listingIds.forEach(id -> history.put(id, new ArrayList<>()));
    jdbc.sql(
            """
            select listing_id, observed_at, price_czk, price_on_request from listing_price
            where listing_id in (:ids)
            order by listing_id, observed_at
            """)
        .param("ids", List.copyOf(listingIds))
        .query(
            (RowCallbackHandler)
                rs ->
                    history
                        .get(rs.getLong("listing_id"))
                        .add(
                            new PricePoint(
                                Rows.instant(rs, "observed_at"),
                                Rows.longOrNull(rs, "price_czk"),
                                rs.getBoolean("price_on_request"))));
    return history;
  }

  /** Every disposition {@code v_property} has, for the filter. */
  public List<String> dispositions() {
    return jdbc.sql(
            "select distinct disposition from v_property where disposition is not null"
                + " order by disposition")
        .query(String.class)
        .list();
  }

  /**
   * The interest profile's maximum price for {@code type} (FLAT, HOUSE, LAND); for any type the
   * largest of the profiles, or null when one has no limit.
   */
  public Long interestMaxPrice(String type) {
    Map<String, Long> max = new HashMap<>();
    jdbc.sql("select property_type, max_price_czk from interest_profile")
        .query(
            (RowCallbackHandler)
                rs -> max.put(rs.getString("property_type"), Rows.longOrNull(rs, "max_price_czk")));
    if (type != null) {
      return max.get(type);
    }
    Long largest = null;
    for (String t : List.of("FLAT", "HOUSE", "LAND")) {
      Long m = max.get(t);
      if (m == null) {
        return null;
      }
      largest = largest == null ? m : Math.max(largest, m);
    }
    return largest;
  }

  // ---------------------------------------------------------------------------------------------

  private static void where(PropertyFilter f, StringBuilder sql, MapSqlParameterSource p) {
    if (!f.includeRemoved()) {
      sql.append("and v.status = 'ACTIVE'\n");
    }
    if (f.type() != null) {
      sql.append("and v.property_type = :type\n");
      p.addValue("type", f.type());
    }
    // an unknown price never excludes a property (like the interest filter)
    if (f.minPrice() != null) {
      sql.append("and (v.best_price_czk is null or v.best_price_czk >= :minPrice)\n");
      p.addValue("minPrice", f.minPrice());
    }
    if (f.maxPrice() != null) {
      sql.append("and (v.best_price_czk is null or v.best_price_czk <= :maxPrice)\n");
      p.addValue("maxPrice", f.maxPrice());
    }
    if (!f.dispositions().isEmpty()) {
      sql.append("and v.disposition in (:dispositions)\n");
      p.addValue("dispositions", f.dispositions());
    }
    if (f.place() != null) {
      sql.append(
          """
          and (lower(translate(coalesce(v.city, ''), :accented, :plain)) like :place escape '\\'
            or lower(translate(coalesce(v.district, ''), :accented, :plain)) like :place escape '\\')
          """);
      p.addValue("accented", ACCENTED);
      p.addValue("plain", PLAIN);
      p.addValue("place", "%" + likeEscape(f.foldedPlace()) + "%");
    }
    switch (f.topFloor()) {
      case "yes" -> sql.append("and (v.property_type <> 'FLAT' or v.top_floor = 'YES')\n");
      case "notno" ->
          sql.append(
              "and (v.property_type <> 'FLAT' or coalesce(v.top_floor, 'UNKNOWN') <> 'NO')\n");
      default -> {}
    }
    if (!f.heating().isEmpty()) {
      sql.append("and exists (select 1 from unnest(v.heating) h where h in (:heating))\n");
      p.addValue("heating", f.heating());
    }
    answer(sql, p, "insulation", f.insulation());
    answer(sql, p, "reconstructed", f.reconstructed());
    if (!f.energyClasses().isEmpty()) {
      sql.append("and v.energy_class in (:energy)\n");
      p.addValue("energy", f.energyClasses());
    }
    if (f.source() != null) {
      sql.append("and :source = any(v.sources)\n");
      p.addValue("source", f.source());
    }
  }

  /** YES / NO compare; UNKNOWN also matches null (no detail read). Column names are fixed. */
  private static void answer(
      StringBuilder sql, MapSqlParameterSource p, String column, String value) {
    if (value == null) {
      return;
    }
    sql.append("and coalesce(v.").append(column).append(", 'UNKNOWN') = :").append(column);
    sql.append('\n');
    p.addValue(column, value);
  }

  static String likeEscape(String s) {
    return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  /** Adds the best listing per source of each property: on the market first, then cheapest. */
  List<PropertyRow> withLinks(List<PropertyRow> rows) {
    if (rows.isEmpty()) {
      return rows;
    }
    Map<Long, Map<String, PropertyRow.SourceLink>> links = new LinkedHashMap<>();
    rows.forEach(r -> links.put(r.propertyId(), new LinkedHashMap<>()));
    jdbc.sql(
            """
            select l.property_id, l.source, l.url, l.status from listing l
            where l.property_id in (:ids)
            order by l.property_id,
              case l.status when 'ACTIVE' then 0 when 'MISSING' then 1 else 2 end,
              l.price_czk asc nulls last, l.id
            """)
        .param("ids", List.copyOf(links.keySet()))
        .query(
            (RowCallbackHandler)
                rs ->
                    links
                        .get(rs.getLong("property_id"))
                        .putIfAbsent(
                            rs.getString("source"),
                            new PropertyRow.SourceLink(
                                rs.getString("source"),
                                rs.getString("url"),
                                rs.getString("status"))));
    return rows.stream()
        .map(r -> r.withLinks(List.copyOf(links.get(r.propertyId()).values())))
        .toList();
  }

  static PropertyRow map(ResultSet rs) throws SQLException {
    return new PropertyRow(
        rs.getLong("property_id"),
        rs.getString("property_type"),
        rs.getString("disposition"),
        rs.getBigDecimal("usable_area_m2"),
        rs.getBigDecimal("land_area_m2"),
        rs.getString("city"),
        rs.getString("district"),
        Rows.doubleOrNull(rs, "lat"),
        Rows.doubleOrNull(rs, "lon"),
        Rows.intOrNull(rs, "listing_count"),
        Rows.intOrNull(rs, "active_listing_count"),
        Rows.strings(rs, "sources"),
        Rows.longOrNull(rs, "best_price_czk"),
        Rows.longOrNull(rs, "max_price_czk"),
        Rows.flag(rs, "price_on_request"),
        Rows.instant(rs, "first_seen_at"),
        Rows.instant(rs, "last_seen_at"),
        rs.getString("status"),
        rs.getString("top_floor"),
        Rows.strings(rs, "heating"),
        rs.getString("insulation"),
        rs.getString("reconstructed"),
        Rows.intOrNull(rs, "reconstruction_year"),
        rs.getString("energy_class"),
        Rows.text(rs, "match_confidence"),
        Rows.flag(rs, "relisted"),
        rs.getBigDecimal("price_per_m2"),
        Rows.longOrNull(rs, "peak_price_czk"),
        rs.getBigDecimal("drop_pct"),
        List.of());
  }
}
