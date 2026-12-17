package cz.propertytracker.web;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Read-only SQL of the bargain page and badges: the view {@code v_bargain} (R__70). */
@Repository
public class BargainQueries {

  /** Rows per page of {@code /bargains}. */
  public static final int PAGE_SIZE = 50;

  /** Values of the {@code kind} filter. */
  public static final List<String> KINDS = List.of("any", "below_median", "price_drop");

  private static final String COLUMNS =
      """
      property_id, below_median, discount_pct, comparable_count, comparable_scope, price_per_m2,
      median_price_per_m2, price_drop, drop_pct, peak_price_czk, drop_since, bargain_kind,
      bargain_score, in_interest
      """;

  private final JdbcClient jdbc;
  private final PropertyQueries properties;

  public BargainQueries(JdbcClient jdbc, PropertyQueries properties) {
    this.jdbc = jdbc;
    this.properties = properties;
  }

  /** One result row: the property and why it is a bargain. */
  public record Row(PropertyRow property, BargainInfo bargain) {}

  /**
   * The bargains among these properties, by property id. Flagged properties (share sale,
   * demolition, auction, lifelong tenancy, easement, rental) are no bargains here: their badge is
   * the red flag.
   */
  public Map<Long, BargainInfo> byProperty(Collection<Long> propertyIds) {
    Map<Long, BargainInfo> out = new HashMap<>();
    if (propertyIds.isEmpty()) {
      return out;
    }
    jdbc.sql("select " + COLUMNS + " from v_bargain where property_id in (:ids) and not flagged")
        .param("ids", List.copyOf(propertyIds))
        .query((rs, n) -> map(rs))
        .list()
        .forEach(b -> out.put(b.propertyId(), b));
    return out;
  }

  /**
   * One page of bargains, biggest discount first. {@code all} false = the interest set only; {@code
   * type} FLAT / HOUSE or null; {@code kind} one of {@link #KINDS} (null = any); {@code
   * showFlagged} false hides the flagged properties.
   */
  public ResultPage<Row> search(
      boolean all, String type, String kind, boolean showFlagged, int page) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    StringBuilder where = new StringBuilder("where true\n");
    if (!all) {
      where.append("and in_interest\n");
    }
    if (!showFlagged) {
      where.append("and not flagged\n");
    }
    if (type != null) {
      where.append("and property_type = :type\n");
      p.addValue("type", type);
    }
    if ("below_median".equals(kind)) {
      where.append("and below_median\n");
    } else if ("price_drop".equals(kind)) {
      where.append("and price_drop\n");
    }
    p.addValue("limit", PAGE_SIZE);
    p.addValue("offset", (long) (Math.max(page, 1) - 1) * PAGE_SIZE);
    long[] total = {0};
    List<BargainInfo> infos =
        jdbc.sql(
                "select "
                    + COLUMNS
                    + ", count(*) over () as total_rows from v_bargain "
                    + where
                    + "order by bargain_score desc nulls last, property_id limit :limit"
                    + " offset :offset")
            .paramSource(p)
            .query((rs, n) -> {
              total[0] = rs.getLong("total_rows");
              return map(rs);
            })
            .list();
    if (infos.isEmpty() && page > 1) {
      // past the last row the window function has no row to read the total from
      total[0] =
          jdbc.sql("select count(*) from v_bargain " + where)
              .paramSource(p)
              .query(Long.class)
              .single();
    }
    Map<Long, PropertyRow> rows = new HashMap<>();
    properties
        .findAll(infos.stream().map(BargainInfo::propertyId).toList())
        .forEach(r -> rows.put(r.propertyId(), r));
    List<Row> result =
        infos.stream()
            .filter(i -> rows.containsKey(i.propertyId()))
            .map(i -> new Row(rows.get(i.propertyId()), i))
            .toList();
    return new ResultPage<>(result, total[0], Math.max(page, 1), PAGE_SIZE);
  }

  private static BargainInfo map(ResultSet rs) throws SQLException {
    return new BargainInfo(
        rs.getLong("property_id"),
        rs.getBoolean("below_median"),
        rs.getBigDecimal("discount_pct"),
        Rows.intOrNull(rs, "comparable_count"),
        rs.getString("comparable_scope"),
        Rows.longOrNull(rs, "price_per_m2"),
        Rows.longOrNull(rs, "median_price_per_m2"),
        rs.getBoolean("price_drop"),
        rs.getBigDecimal("drop_pct"),
        Rows.longOrNull(rs, "peak_price_czk"),
        Rows.instant(rs, "drop_since"),
        rs.getString("bargain_kind"),
        rs.getBigDecimal("bargain_score"),
        rs.getBoolean("in_interest"));
  }
}
