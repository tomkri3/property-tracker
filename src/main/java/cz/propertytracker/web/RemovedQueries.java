package cz.propertytracker.web;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The removed page: {@code v_removed_listings} without the listings sold before tracking (no
 * removal date, no time on the market), in three lists:
 *
 * <ul>
 *   <li>{@link Kind#PROBABLY_SOLD}: no other listing of the same property is ACTIVE or MISSING (a
 *       listing without a property counts as alone). P2-A's {@code relisted} flag is information
 *       only and does not exclude a listing: a removal that a re-post followed, and the re-post
 *       removed later too, is a sale.
 *   <li>{@link Kind#LISTED_ELSEWHERE}: another listing of the property is ACTIVE or MISSING; the
 *       row says where.
 *   <li>{@link Kind#RELISTED}: the removal was followed by a re-post (the {@code relisted} column).
 * </ul>
 */
@Repository
public class RemovedQueries {

  /**
   * One removed listing.
   *
   * @param propertyId P2-A's appended {@code property_id}, or null
   */
  public record RemovedRow(
      long listingId,
      String source,
      String url,
      String title,
      String propertyType,
      String disposition,
      BigDecimal usableAreaM2,
      BigDecimal landAreaM2,
      String localityText,
      String city,
      String district,
      String status,
      Instant removedAt,
      String removalEvidence,
      Long firstPriceCzk,
      Long lastPriceCzk,
      BigDecimal discountPct,
      BigDecimal pricePerM2,
      Integer daysOnMarket,
      Long propertyId,
      boolean relisted,
      List<Elsewhere> elsewhere) {

    public RemovedRow {
      elsewhere = elsewhere == null ? List.of() : List.copyOf(elsewhere);
    }

    /** {@link #url()} if it may be linked, else null ({@link Format#safeUrl}). */
    public String safeUrl() {
      return Format.safeUrl(url);
    }
  }

  /** The three lists of the page. */
  public enum Kind {
    PROBABLY_SOLD,
    LISTED_ELSEWHERE,
    RELISTED
  }

  /**
   * Another listing of the same property that is still on the market.
   *
   * @param status ACTIVE or MISSING
   */
  public record Elsewhere(long listingId, String source, String url, String status) {

    /** {@link #url()} if it may be linked, else null ({@link Format#safeUrl}). */
    public String safeUrl() {
      return Format.safeUrl(url);
    }
  }

  /** No other listing of the removed listing's property is on the market (or it has none). */
  private static final String ALONE =
      """
      not exists (select 1 from listing a where a.property_id = v.property_id
                  and a.id <> v.listing_id and a.status in ('ACTIVE', 'MISSING'))
      """;

  private final JdbcClient jdbc;

  public RemovedQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Newest removals first, one page of one of the three lists. */
  public ResultPage<RemovedRow> page(Kind kind, int page, int pageSize) {
    long[] total = {0};
    List<RemovedRow> rows =
        jdbc.sql(
                """
                select v.listing_id, v.source, v.url, v.title, v.property_type, v.disposition,
                  v.usable_area_m2, v.land_area_m2, v.locality_text, v.city, v.district, v.status,
                  v.removed_at, v.removal_evidence, v.first_price_czk, v.last_price_czk,
                  v.discount_pct, v.price_per_m2, v.days_on_market,
                  (select p.property_id from v_property p
                   where p.property_id = v.property_id) as property_id,
                  coalesce(v.relisted, false) as relisted,
                  count(*) over () as total
                from v_removed_listings v
                where\s\
                """
                    + where(kind)
                    + """

                    order by v.removed_at desc nulls last, v.listing_id desc
                    limit :limit offset :offset
                    """)
            .param("limit", pageSize)
            .param("offset", (long) (page - 1) * pageSize)
            .query((rs, n) -> {
              total[0] = rs.getLong("total");
              return new RemovedRow(
                  rs.getLong("listing_id"),
                  rs.getString("source"),
                  rs.getString("url"),
                  rs.getString("title"),
                  rs.getString("property_type"),
                  rs.getString("disposition"),
                  rs.getBigDecimal("usable_area_m2"),
                  rs.getBigDecimal("land_area_m2"),
                  rs.getString("locality_text"),
                  rs.getString("city"),
                  rs.getString("district"),
                  rs.getString("status"),
                  Rows.instant(rs, "removed_at"),
                  rs.getString("removal_evidence"),
                  Rows.longOrNull(rs, "first_price_czk"),
                  Rows.longOrNull(rs, "last_price_czk"),
                  rs.getBigDecimal("discount_pct"),
                  rs.getBigDecimal("price_per_m2"),
                  Rows.intOrNull(rs, "days_on_market"),
                  Rows.longOrNull(rs, "property_id"),
                  Rows.flag(rs, "relisted"),
                  List.of());
            })
            .list();
    if (rows.isEmpty() && page > 1) {
      total[0] =
          jdbc.sql("select count(*) from v_removed_listings v where " + where(kind))
              .query(Long.class)
              .single();
    }
    if (kind == Kind.LISTED_ELSEWHERE) {
      rows = withElsewhere(rows);
    }
    return new ResultPage<>(rows, total[0], page, pageSize);
  }

  private static String where(Kind kind) {
    return switch (kind) {
      case PROBABLY_SOLD -> "not v.sold_before_tracking and " + ALONE;
      case LISTED_ELSEWHERE -> "not v.sold_before_tracking and not " + ALONE;
      case RELISTED -> "not v.sold_before_tracking and coalesce(v.relisted, false)";
    };
  }

  /** Adds, to each row, the other listings of its property that are still on the market. */
  private List<RemovedRow> withElsewhere(List<RemovedRow> rows) {
    List<Long> properties =
        rows.stream().map(RemovedRow::propertyId).filter(Objects::nonNull).distinct().toList();
    if (properties.isEmpty()) {
      return rows;
    }
    Map<Long, List<Elsewhere>> byProperty = new LinkedHashMap<>();
    jdbc.sql(
            """
            select id, property_id, source, url, status from listing
            where property_id in (:ids) and status in ('ACTIVE', 'MISSING')
            order by property_id, (status = 'ACTIVE') desc, source, id
            """)
        .param("ids", properties)
        .query(
            (RowCallbackHandler)
                rs ->
                    byProperty
                        .computeIfAbsent(rs.getLong("property_id"), k -> new ArrayList<>())
                        .add(
                            new Elsewhere(
                                rs.getLong("id"),
                                rs.getString("source"),
                                rs.getString("url"),
                                rs.getString("status"))));
    return rows.stream()
        .map(r ->
            new RemovedRow(
                r.listingId(),
                r.source(),
                r.url(),
                r.title(),
                r.propertyType(),
                r.disposition(),
                r.usableAreaM2(),
                r.landAreaM2(),
                r.localityText(),
                r.city(),
                r.district(),
                r.status(),
                r.removedAt(),
                r.removalEvidence(),
                r.firstPriceCzk(),
                r.lastPriceCzk(),
                r.discountPct(),
                r.pricePerM2(),
                r.daysOnMarket(),
                r.propertyId(),
                r.relisted(),
                r.propertyId() == null
                    ? List.of()
                    : byProperty.getOrDefault(r.propertyId(), List.of())))
        .toList();
  }
}
