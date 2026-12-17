package cz.propertytracker.watchlist;

import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of the watchlist: the {@code watchlist} table, watchlist-only {@code listing} rows, the
 * {@code v_watchlist} view and the refresher's candidates. Listing values are only ever changed by
 * the lifecycle service; this class inserts a bare row for a URL no crawl has seen yet.
 */
@Repository
public class WatchlistRepository {

  /**
   * A watched listing the refresher may fetch.
   *
   * @param ref the listing
   * @param source {@code listing.source}
   * @param partitionKey {@code listing.partition_key}; null = only the watchlist covers it
   */
  public record Candidate(ListingRef ref, String source, String partitionKey) {}

  private final JdbcClient jdbc;

  public WatchlistRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The listing of ({@code source}, {@code externalId}); inserts a watchlist-only row (status
   * ACTIVE, {@code partition_key} null, the URL's type hint) if no crawl has stored it yet. An
   * existing row is left as it is.
   *
   * @return the listing id
   */
  long upsertListing(String source, String externalId, String url, PropertyType type, Instant now) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("source", source, Types.VARCHAR);
    p.addValue("externalId", externalId, Types.VARCHAR);
    p.addValue("url", url, Types.VARCHAR);
    p.addValue("type", type.name(), Types.VARCHAR);
    p.addValue("now", ts(now), Types.TIMESTAMP_WITH_TIMEZONE);
    Optional<Long> inserted =
        jdbc.sql(
                """
                insert into listing (source, external_id, url, partition_key, property_type,
                  status, first_seen_at, last_seen_at)
                values (:source, :externalId, :url, null, :type, 'ACTIVE', :now, :now)
                on conflict (source, external_id) do nothing
                returning id
                """)
            .paramSource(p)
            .query(Long.class)
            .optional();
    return inserted.orElseGet(() ->
        jdbc.sql("select id from listing where source = :source and external_id = :externalId")
            .paramSource(p)
            .query(Long.class)
            .single());
  }

  /**
   * Inserts the watchlist row, or reactivates an inactive one (new {@code added_at}, {@code
   * added_via} and {@code note}).
   *
   * @return false if the listing is already actively watched (nothing changed)
   */
  boolean watch(long listingId, Instant now, String addedVia, String note) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("id", listingId, Types.BIGINT);
    p.addValue("now", ts(now), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("via", addedVia, Types.VARCHAR);
    p.addValue("note", note, Types.VARCHAR);
    return jdbc.sql(
            """
            insert into watchlist (listing_id, added_at, added_via, note, active)
            values (:id, :now, :via, :note, true)
            on conflict (listing_id) do update
              set active = true, added_at = excluded.added_at, added_via = excluded.added_via,
                  note = excluded.note
              where not watchlist.active
            returning listing_id
            """)
        .paramSource(p)
        .query(Long.class)
        .optional()
        .isPresent();
  }

  /** Number of actively watched listings. */
  int activeCount() {
    return jdbc.sql("select count(*) from watchlist where active").query(Integer.class).single();
  }

  /**
   * Takes one live fetch from the budget of {@code day} (a Europe/Prague date), atomically and
   * persistently ({@code watchlist_fetch_budget}, V8).
   *
   * @param max fetches allowed that day; 0 or less allows none
   * @return false if the budget of the day is used up (nothing is counted)
   */
  boolean takeFetch(LocalDate day, int max) {
    if (max <= 0) {
      return false;
    }
    jdbc.sql("delete from watchlist_fetch_budget where day < :old")
        .param("old", day.minusDays(60))
        .update();
    return jdbc.sql(
            """
            insert into watchlist_fetch_budget (day, fetches) values (:day, 1)
            on conflict (day) do update set fetches = watchlist_fetch_budget.fetches + 1
              where watchlist_fetch_budget.fetches < :max
            returning fetches
            """)
        .param("day", day)
        .param("max", max)
        .query(Integer.class)
        .optional()
        .isPresent();
  }

  /** Fetches taken from the budget of {@code day}. */
  int fetchesOn(LocalDate day) {
    return jdbc.sql("select coalesce(sum(fetches), 0) from watchlist_fetch_budget where day = :day")
        .param("day", day)
        .query(Integer.class)
        .single();
  }

  /**
   * Stops watching the listing ({@code active = false}; the row and the listing stay).
   *
   * @return false if it was not actively watched
   */
  boolean unwatch(long listingId) {
    return jdbc.sql("update watchlist set active = false where listing_id = :id and active")
            .param("id", listingId)
            .update()
        == 1;
  }

  /**
   * Deletes a listing that only the watchlist knows and that was never observed (no crawl, no
   * applied detail; a fetch that found no sale, NOT_SALE, counts as none: FIX-D), with its
   * watchlist row (FIX-B: a URL that turned out not to be a sale).
   *
   * @return false if the listing has data of its own and was kept
   */
  boolean deleteUnobservedWatchOnly(long listingId) {
    return jdbc.sql(
                """
                delete from listing
                where id = :id and partition_key is null
                  and (detail_fetched_at is null or last_detail_status = 'NOT_SALE')
                  and not exists (select 1 from listing_detail d where d.listing_id = listing.id)
                  and not exists (select 1 from listing_price p where p.listing_id = listing.id)
                """)
            .param("id", listingId)
            .update()
        == 1;
  }

  /** The listing as an adapter sees it. */
  Optional<ListingRef> ref(long listingId) {
    return jdbc.sql("select id, external_id, url, property_type from listing where id = :id")
        .param("id", listingId)
        .query(WatchlistRepository::mapRef)
        .optional();
  }

  /**
   * Actively watched listings in status ACTIVE or MISSING (REMOVED and SOLD_CONFIRMED are final for
   * the watchlist), the least recently detail-fetched first. The caller filters them with {@link
   * WatchlistPolicy#refreshes}.
   */
  List<Candidate> refreshCandidates() {
    return jdbc.sql(
            """
            select l.id, l.external_id, l.url, l.property_type, l.source, l.partition_key
            from watchlist w
            join listing l on l.id = w.listing_id
            where w.active and l.status in ('ACTIVE', 'MISSING')
            order by l.source, l.detail_fetched_at asc nulls first, w.added_at, l.id
            """)
        .query((rs, n) ->
            new Candidate(mapRef(rs, n), rs.getString("source"), rs.getString("partition_key")))
        .list();
  }

  /** Every actively watched listing ({@code v_watchlist}), newest first, with price history. */
  List<WatchedListing> watched() {
    List<WatchedListing> rows =
        jdbc.sql("select * from v_watchlist order by added_at desc, listing_id desc")
            .query(WatchlistRepository::mapWatched)
            .list();
    return withHistory(rows);
  }

  /** One actively watched listing with its price history. */
  Optional<WatchedListing> watched(long listingId) {
    List<WatchedListing> rows =
        jdbc.sql("select * from v_watchlist where listing_id = :id")
            .param("id", listingId)
            .query(WatchlistRepository::mapWatched)
            .list();
    return withHistory(rows).stream().findFirst();
  }

  private List<WatchedListing> withHistory(List<WatchedListing> rows) {
    if (rows.isEmpty()) {
      return rows;
    }
    Map<Long, List<WatchedListing.PricePoint>> history = new LinkedHashMap<>();
    rows.forEach(r -> history.put(r.listingId(), new ArrayList<>()));
    jdbc.sql(
            """
            select listing_id, observed_at, price_czk, price_on_request from listing_price
            where listing_id in (:ids)
            order by listing_id, observed_at
            """)
        .param("ids", List.copyOf(history.keySet()))
        .query(
            (RowCallbackHandler)
                rs ->
                    history
                        .get(rs.getLong("listing_id"))
                        .add(
                            new WatchedListing.PricePoint(
                                instant(rs, "observed_at"),
                                rs.getObject("price_czk", Long.class),
                                rs.getBoolean("price_on_request"))));
    return rows.stream().map(r -> r.withPriceHistory(history.get(r.listingId()))).toList();
  }

  // ---------------------------------------------------------------------------------------------

  private static ListingRef mapRef(ResultSet rs, int n) throws SQLException {
    return new ListingRef(
        rs.getLong("id"),
        rs.getString("external_id"),
        rs.getString("url"),
        PropertyType.valueOf(rs.getString("property_type")));
  }

  private static WatchedListing mapWatched(ResultSet rs, int n) throws SQLException {
    return new WatchedListing(
        rs.getLong("listing_id"),
        rs.getString("source"),
        rs.getString("external_id"),
        rs.getString("url"),
        rs.getString("title"),
        rs.getString("property_type"),
        rs.getString("property_subtype"),
        rs.getString("disposition"),
        rs.getBigDecimal("usable_area_m2"),
        rs.getBigDecimal("land_area_m2"),
        rs.getString("locality_text"),
        rs.getString("city"),
        rs.getString("district"),
        rs.getObject("lat", Double.class),
        rs.getObject("lon", Double.class),
        rs.getObject("price_czk", Long.class),
        rs.getBoolean("price_on_request"),
        rs.getString("price_note"),
        rs.getBigDecimal("price_per_m2"),
        rs.getObject("first_price_czk", Long.class),
        rs.getBigDecimal("price_change_pct"),
        rs.getString("top_floor"),
        rs.getObject("floor_np", Integer.class),
        rs.getObject("floors_total", Integer.class),
        rs.getString("status"),
        rs.getBoolean("reserved"),
        rs.getString("seller_kind"),
        rs.getString("agency_name"),
        instant(rs, "first_seen_at"),
        instant(rs, "last_seen_at"),
        instant(rs, "source_created_at"),
        rs.getObject("days_on_market", Integer.class),
        strings(rs.getArray("flags")),
        instant(rs, "removed_at"),
        rs.getString("removal_evidence"),
        rs.getString("last_detail_status"),
        rs.getInt("price_points"),
        instant(rs, "added_at"),
        rs.getString("added_via"),
        rs.getString("note"),
        instant(rs, "last_checked_at"),
        List.of(),
        null);
  }

  private static List<String> strings(Array array) throws SQLException {
    if (array == null) {
      return List.of();
    }
    try {
      return Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    } finally {
      array.free();
    }
  }

  static OffsetDateTime ts(Instant instant) {
    return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
  }

  static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
  }
}
