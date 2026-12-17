package cz.propertytracker.web;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of the "New" inbox. The seen state is {@code listing_seen}, one row per listing (V9): a
 * property is new while an ACTIVE or MISSING listing of it has no row, so a seen property that gets
 * another listing resurfaces by itself, and the state survives a rebuild of the property ids. Every
 * value is a bind parameter.
 */
@Repository("inboxQueries")
public class InboxQueries {

  private static final Logger log = LoggerFactory.getLogger(InboxQueries.class);

  /** Most rows the page shows (and "mark all seen" marks). */
  public static final int MAX_ROWS = 200;

  /**
   * One row per property with unseen listings: the newest first-seen time of them, their sources,
   * whether one of them relisted a removed listing, and whether the property has a seen listing
   * (then the new listing is "new on <source>" rather than a brand new property).
   */
  private static final String UNSEEN =
      """
      select l.property_id,
             max(l.first_seen_at) as new_at,
             array_agg(distinct l.source order by l.source) as new_sources,
             bool_or(exists (select 1 from listing r where r.relisted_as_listing_id = l.id))
               as relist,
             exists (select 1 from listing x join listing_seen xs on xs.listing_id = x.id
                     where x.property_id = l.property_id) as had_seen
      from listing l
      where l.property_id is not null
        and l.status in ('ACTIVE', 'MISSING')
        and l.last_detail_status is distinct from 'NOT_SALE'
        and not exists (select 1 from listing_seen s where s.listing_id = l.id)
      group by l.property_id
      """;

  /**
   * A listing link of an inbox row.
   *
   * @param unseen the listing itself is not seen yet
   */
  public record Link(long listingId, String source, String status, boolean unseen) {}

  /**
   * One inbox row.
   *
   * @param newAt when the newest unseen listing was first seen
   * @param newSources the sources of the unseen listings
   * @param relisted an unseen listing re-posts a removed one
   * @param hadSeen the property has seen listings too: the row is "new on a source" or "relisted"
   */
  public record Row(
      PropertyRow property,
      List<Link> links,
      Instant newAt,
      List<String> newSources,
      boolean relisted,
      boolean hadSeen) {}

  /** What {@code /go/{listingId}} needs: the stored URL and the listing's property. */
  public record Target(String url, Long propertyId) {}

  private final JdbcClient jdbc;
  private final PropertyQueries properties;
  private final InboxProperties rules;

  public InboxQueries(JdbcClient jdbc, PropertyQueries properties, InboxProperties rules) {
    this.jdbc = jdbc;
    this.properties = properties;
    this.rules = rules;
  }

  /** The inbox rules of the configuration, for the page. */
  public InboxProperties rules() {
    return rules;
  }

  /**
   * The inbox rules on the interest set ({@code v} is {@code v_interest_properties}); empty for the
   * "all properties" scope. Unknown price, disposition (flats) or town excludes. Binds {@code
   * requirePrice}, {@code minRooms}, {@code cities} (lower case) and {@code cityRx}.
   */
  private static String ruleClause(boolean all) {
    return all
        ? ""
        : """
        and (not :requirePrice or (v.best_price_czk is not null and not v.price_on_request))
        and (v.property_type <> 'FLAT' or cast(:minRooms as int) is null
             or (v.disposition ~ '^[0-9]+\\+'
                 and cast(substring(v.disposition from '^[0-9]+') as int)
                     >= cast(:minRooms as int)))
        and (cardinality(cast(:cities as text[])) = 0
             or lower(v.city) = any (cast(:cities as text[]))
             or (v.city is null and exists (
                   select 1 from listing tl
                   where tl.property_id = v.property_id
                     and tl.locality_text ~* any (cast(:cityRx as text[])))))
        """;
  }

  private JdbcClient.StatementSpec bound(JdbcClient.StatementSpec spec) {
    return spec.param("requirePrice", rules.requirePrice())
        .param("minRooms", rules.flatMinRooms(), java.sql.Types.INTEGER)
        .param(
            "cities", new org.springframework.jdbc.support.SqlArrayValue("text", rules.cityNames()))
        .param(
            "cityRx",
            new org.springframework.jdbc.support.SqlArrayValue("text", rules.cityPatterns()));
  }

  /** Sort keys of the inbox (the order-by clauses are fixed; nothing of the request is spliced). */
  public static final List<String> SORTS = List.of("newest", "price", "ppm", "bargain");

  private static final Map<String, String> ORDER =
      Map.of(
          "newest", "u.new_at desc nulls last, v.property_id desc",
          "price", "v.best_price_czk asc nulls last, v.property_id desc",
          "ppm", "price_per_m2 asc nulls last, v.property_id desc",
          "bargain",
              "bg.discount_pct desc nulls last, u.new_at desc nulls last, v.property_id desc");

  /**
   * The inbox, newest first: the interest set (narrowed by the inbox rules), or with {@code all}
   * every active property.
   */
  public List<Row> inbox(boolean all) {
    return inbox(all, "newest", null);
  }

  /**
   * The inbox in a sort order ({@link #SORTS}; unknown = newest) and, with {@code type} FLAT or
   * HOUSE, of one type. {@code bargain} orders by {@code v_bargain.discount_pct}, rows without a
   * comparison last.
   */
  public List<Row> inbox(boolean all, String sort, String type) {
    String key = ORDER.containsKey(sort) ? sort : "newest";
    String sql =
        PropertyQueries.SELECT
            + ", u.new_at, u.new_sources, u.relist, u.had_seen\nfrom "
            + view(all)
            + " v\n"
            + PropertyQueries.PEAK
            + "join ("
            + UNSEEN
            + ") u on u.property_id = v.property_id\n"
            + ("bargain".equals(key)
                ? "left join v_bargain bg on bg.property_id = v.property_id\n"
                : "")
            + "where v.status = 'ACTIVE'\n"
            + "  and (cast(:type as text) is null or v.property_type = :type)\n"
            + ruleClause(all)
            + "order by "
            + ORDER.get(key)
            + "\nlimit :limit";
    record Raw(
        PropertyRow row, Instant newAt, List<String> sources, boolean relist, boolean seen) {}
    List<Raw> raw =
        bound(jdbc.sql(sql))
            .param("limit", MAX_ROWS)
            .param("type", typeOrNull(type))
            .query((rs, n) ->
                new Raw(
                    PropertyQueries.map(rs),
                    Rows.instant(rs, "new_at"),
                    Rows.strings(rs, "new_sources"),
                    rs.getBoolean("relist"),
                    rs.getBoolean("had_seen")))
            .list();
    Map<Long, List<Link>> links = links(raw.stream().map(r -> r.row().propertyId()).toList());
    return raw.stream()
        .map(r ->
            new Row(
                r.row(),
                links.getOrDefault(r.row().propertyId(), List.of()),
                r.newAt(),
                r.sources(),
                r.relist(),
                r.seen()))
        .toList();
  }

  /** The number of properties of the interest set in the inbox: the badge of the navigation. */
  public long unseenCount() {
    try {
      return bound(
              jdbc.sql(
                  "select count(*) from v_interest_properties v join ("
                      + UNSEEN
                      + ") u on u.property_id = v.property_id where v.status = 'ACTIVE'\n"
                      + ruleClause(false)))
          .query(Long.class)
          .single();
    } catch (DataAccessException e) {
      log.warn("cannot count the unseen properties", e);
      return 0;
    }
  }

  /** The number of properties in the inbox of a scope (for the page heading). */
  public long count(boolean all) {
    return count(all, null);
  }

  /** {@link #count(boolean)} of one type (FLAT, HOUSE or LAND; null = any). */
  public long count(boolean all, String type) {
    return bound(
            jdbc.sql(
                "select count(*) from "
                    + view(all)
                    + " v join ("
                    + UNSEEN
                    + ") u on u.property_id = v.property_id where v.status = 'ACTIVE'"
                    + " and (cast(:type as text) is null or v.property_type = :type)\n"
                    + ruleClause(all)))
        .param("type", typeOrNull(type))
        .query(Long.class)
        .single();
  }

  /**
   * Marks every listing of the property seen that was first seen at or before {@code asOf} (null =
   * all): a listing that arrived after the page was drawn stays new. Returns the listings marked.
   */
  public int markProperty(long propertyId, Instant asOf) {
    return markProperties(List.of(propertyId), asOf);
  }

  /** {@link #markProperty} for several properties. */
  public int markProperties(Collection<Long> propertyIds, Instant asOf) {
    if (propertyIds.isEmpty()) {
      return 0;
    }
    return jdbc.sql(
            """
            insert into listing_seen (listing_id, seen_at)
            select l.id, now() from listing l
            where l.property_id in (:ids)
              and (cast(:asOf as timestamptz) is null or l.first_seen_at <= cast(:asOf as timestamptz))
            on conflict (listing_id) do nothing
            """)
        .param("ids", List.copyOf(propertyIds))
        .param(
            "asOf",
            asOf == null ? null : asOf.atOffset(java.time.ZoneOffset.UTC),
            java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
        .update();
  }

  /** Marks one listing seen (a listing that has no property yet). */
  public int markListing(long listingId) {
    return jdbc.sql(
            "insert into listing_seen (listing_id, seen_at) values (:id, now())"
                + " on conflict (listing_id) do nothing")
        .param("id", listingId)
        .update();
  }

  /** The stored URL and property of a listing, or empty for an unknown id. */
  public Optional<Target> target(long listingId) {
    return jdbc.sql("select url, property_id from listing where id = :id")
        .param("id", listingId)
        .query((rs, n) -> new Target(rs.getString("url"), Rows.longOrNull(rs, "property_id")))
        .optional();
  }

  /** FLAT, HOUSE or LAND, anything else (all, unknown) is no filter. */
  static String typeOrNull(String type) {
    return "FLAT".equals(type) || "HOUSE".equals(type) || "LAND".equals(type) ? type : null;
  }

  private static String view(boolean all) {
    return all ? "v_property" : "v_interest_properties";
  }

  /** One link per source and property: on the market first, then the cheapest. */
  private Map<Long, List<Link>> links(List<Long> propertyIds) {
    Map<Long, Map<String, Link>> bySource = new LinkedHashMap<>();
    if (propertyIds.isEmpty()) {
      return Map.of();
    }
    propertyIds.forEach(id -> bySource.put(id, new LinkedHashMap<>()));
    jdbc.sql(
            """
            select l.property_id, l.id, l.source, l.status,
                   not exists (select 1 from listing_seen s where s.listing_id = l.id) as unseen
            from listing l
            where l.property_id in (:ids)
            order by l.property_id,
              case l.status when 'ACTIVE' then 0 when 'MISSING' then 1 else 2 end,
              not exists (select 1 from listing_seen s where s.listing_id = l.id) desc,
              l.price_czk asc nulls last, l.id
            """)
        .param("ids", propertyIds)
        .query(
            (RowCallbackHandler)
                rs ->
                    bySource
                        .get(rs.getLong("property_id"))
                        .putIfAbsent(
                            rs.getString("source"),
                            new Link(
                                rs.getLong("id"),
                                rs.getString("source"),
                                rs.getString("status"),
                                rs.getBoolean("unseen"))));
    Map<Long, List<Link>> out = new LinkedHashMap<>();
    bySource.forEach((id, m) -> out.put(id, List.copyOf(m.values())));
    return out;
  }
}
