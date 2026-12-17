package cz.propertytracker.web;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of the "Changes" page and the MCP tool {@code recent_changes}: what happened to listings in
 * the last days, newest first.
 *
 * <p>Sources of events, all keyed by LISTING (property ids are rebuilt by the matching run) and
 * joined to {@code v_property} at read time:
 *
 * <ul>
 *   <li>price changes: read from {@code listing_price} (consecutive numeric prices of one listing
 *       that differ), never stored twice;
 *   <li>status and reservation changes: {@code listing_event} (V12), written by the lifecycle;
 *   <li>a property-level re-post: {@code listing.relisted_at} / {@code relisted_as_listing_id} (the
 *       matcher), shown as RELISTED on the new listing.
 * </ul>
 *
 * Interest scope: the property is in {@code v_interest_properties}, or it is no longer active (that
 * view lists active properties only) and its last merged values fit the profile of its type (a null
 * or empty limit is none, an unknown value never excludes), so a gone property of interest still
 * shows.
 */
@Repository
public class ChangesQueries {

  /** Most rows one answer holds. */
  public static final int MAX_ROWS = 500;

  /** Kinds, as shown and as the MCP tool takes them. */
  public static final List<String> KINDS =
      List.of(
          "PRICE_DROP",
          "PRICE_RISE",
          "RESERVED",
          "UNRESERVED",
          "REMOVED",
          "SOLD_CONFIRMED",
          "RELISTED");

  /**
   * One event.
   *
   * @param kind one of {@link #KINDS}
   * @param approximate backfilled: the time is the source's removal date, not a detection time
   * @param oldPrice,newPrice for price events
   * @param pct price change in % (positive: up), for price events
   * @param probablySold REMOVED, and no other listing of the property is ACTIVE or MISSING
   * @param expired REMOVED because the listing expired (not a sale)
   * @param listedElsewhere REMOVED while another listing of the property is on the market
   * @param propertyStatus the property's status now
   */
  public record Change(
      Instant at,
      String kind,
      boolean approximate,
      long listingId,
      String source,
      long propertyId,
      String propertyType,
      String disposition,
      BigDecimal usableAreaM2,
      BigDecimal landAreaM2,
      String city,
      String district,
      Long bestPriceCzk,
      boolean priceOnRequest,
      String propertyStatus,
      Long oldPrice,
      Long newPrice,
      BigDecimal pct,
      boolean probablySold,
      boolean expired,
      boolean listedElsewhere) {}

  private static final String EVENTS =
      """
      select p.listing_id, p.observed_at as at,
             case when p.price_czk < p.prev then 'PRICE_DROP' else 'PRICE_RISE' end as kind,
             false as approx, p.prev as old_price, p.price_czk as new_price, null::text as evidence
      from (select listing_id, observed_at, price_czk,
                   lag(price_czk) over (partition by listing_id order by observed_at) as prev
            from listing_price) p
      where p.observed_at >= :since and p.price_czk is not null and p.prev is not null
        and p.price_czk <> p.prev
      union all
      select e.listing_id, e.occurred_at, e.kind, e.approximate, null::bigint, null::bigint,
             case when e.kind in ('REMOVED', 'SOLD_CONFIRMED') then e.new_value end
      from listing_event e
      where e.occurred_at >= :since
      union all
      select r.relisted_as_listing_id, r.relisted_at, 'RELISTED', false, null::bigint,
             null::bigint, null::text
      from listing r
      where r.relisted_at >= :since and r.relisted_as_listing_id is not null
      """;

  /** The interest profile applied to a property that is not active any more. */
  private static final String FITS_PROFILE =
      """
      exists (select 1 from interest_profile ip
              where ip.property_type = v.property_type
                and not (v.property_type = 'LAND' and exists (
                      select 1 from listing k
                      where k.property_id = v.property_id and k.property_subtype = 'ostatni'))
                and (ip.max_price_czk is null or v.best_price_czk is null
                     or v.price_on_request or v.best_price_czk <= ip.max_price_czk)
                and (ip.min_price_czk is null or v.best_price_czk is null
                     or v.price_on_request or v.best_price_czk >= ip.min_price_czk)
                and (ip.min_area_m2 is null or v.usable_area_m2 is null
                     or v.usable_area_m2 >= ip.min_area_m2)
                and (ip.min_land_m2 is null or v.land_area_m2 is null
                     or v.land_area_m2 >= ip.min_land_m2)
                and (cardinality(ip.dispositions) = 0 or v.disposition is null
                     or v.disposition = any (ip.dispositions))
                and (cardinality(ip.districts) = 0 or v.district is null
                     or v.district = any (ip.districts))
                and (not ip.top_floor_only or v.property_type <> 'FLAT'
                     or v.top_floor = 'YES'
                     or (ip.include_unknown_floor and (v.top_floor is null
                                                       or v.top_floor = 'UNKNOWN'))))
      """;

  private final JdbcClient jdbc;

  public ChangesQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Events of the last {@code days} days (counted from {@code now}), newest first, at most {@link
   * #MAX_ROWS}.
   *
   * @param interestOnly the interest set (default of the page) or every property
   * @param type FLAT, HOUSE, LAND or null (any)
   * @param kind one of {@link #KINDS} or null (any)
   */
  public List<Change> recent(
      Instant now, int days, boolean interestOnly, String type, String kind) {
    String sql =
        """
        select ev.at, ev.kind, ev.approx, ev.listing_id, l.source, l.removal_evidence,
               v.property_id, v.property_type, v.disposition, v.usable_area_m2, v.land_area_m2, v.city,
               v.district, v.best_price_czk, v.price_on_request, v.status as property_status,
               ev.old_price, ev.new_price, ev.evidence,
               (ev.kind = 'REMOVED' and not exists (
                  select 1 from listing a where a.property_id = l.property_id
                    and a.id <> l.id and a.status in ('ACTIVE', 'MISSING'))) as alone,
               exists (select 1 from listing a where a.property_id = l.property_id
                         and a.id <> l.id and a.status in ('ACTIVE', 'MISSING')) as elsewhere
        from (
        """
            + EVENTS
            + """
            ) ev
            join listing l on l.id = ev.listing_id
            join v_property v on v.property_id = l.property_id
            """
            + (interestOnly
                ? "left join v_interest_properties vi on vi.property_id = v.property_id\n"
                : "")
            + """
            where (cast(:type as text) is null or v.property_type = :type)
              and (cast(:kind as text) is null or ev.kind = :kind)
            """
            + (interestOnly
                ? "  and (vi.property_id is not null or (v.status <> 'ACTIVE' and "
                    + FITS_PROFILE
                    + "))\n"
                : "")
            + """
            order by ev.at desc, ev.listing_id desc, ev.kind
            limit :limit
            """;
    return jdbc.sql(sql)
        .param("since", java.sql.Timestamp.from(now.minus(java.time.Duration.ofDays(days))))
        .param("type", InboxQueries.typeOrNull(type))
        .param("kind", kind != null && KINDS.contains(kind) ? kind : null)
        .param("limit", MAX_ROWS)
        .query((rs, n) -> {
          Long oldPrice = Rows.longOrNull(rs, "old_price");
          Long newPrice = Rows.longOrNull(rs, "new_price");
          BigDecimal pct =
              oldPrice == null || newPrice == null || oldPrice == 0
                  ? null
                  : BigDecimal.valueOf(newPrice - oldPrice)
                      .multiply(BigDecimal.valueOf(100))
                      .divide(BigDecimal.valueOf(oldPrice), 1, RoundingMode.HALF_UP);
          boolean expired = "expired".equals(rs.getString("evidence"));
          boolean alone = rs.getBoolean("alone");
          return new Change(
              Rows.instant(rs, "at"),
              rs.getString("kind"),
              rs.getBoolean("approx"),
              rs.getLong("listing_id"),
              rs.getString("source"),
              rs.getLong("property_id"),
              rs.getString("property_type"),
              rs.getString("disposition"),
              rs.getBigDecimal("usable_area_m2"),
              rs.getBigDecimal("land_area_m2"),
              rs.getString("city"),
              rs.getString("district"),
              Rows.longOrNull(rs, "best_price_czk"),
              rs.getBoolean("price_on_request"),
              rs.getString("property_status"),
              oldPrice,
              newPrice,
              pct,
              alone && !expired,
              expired,
              "REMOVED".equals(rs.getString("kind")) && rs.getBoolean("elsewhere"));
        })
        .list();
  }
}
