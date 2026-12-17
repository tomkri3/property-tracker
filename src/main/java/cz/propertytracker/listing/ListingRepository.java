package cz.propertytracker.listing;

import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL for {@code listing}, {@code listing_price} and {@code listing_detail} ({@link JdbcClient}).
 * Callers hold the transaction; timestamps come from the caller's clock, never from SQL {@code
 * now()}. Locations are written as {@code ST_SetSRID(ST_MakePoint(lon, lat), 4326)::geography}.
 */
@Repository
public class ListingRepository {

  private static final String COLUMNS =
      """
      id, source, external_id, url, partition_key, property_type, property_subtype, title,
      disposition, floor_np, floors_total, underground_floors, top_floor, top_floor_evidence,
      usable_area_m2, land_area_m2, locality_text, city, district, region, postcode,
      ST_Y(location::geometry) as lat, ST_X(location::geometry) as lon, agency_name, agency_ref,
      seller_kind, seller_group_hash, price_czk, price_on_request, price_note, status, reserved,
      first_seen_at, last_seen_at, missing_since, missing_complete_runs, removed_at,
      removal_evidence, source_created_at, expires_at, detail_fetched_at, last_detail_status,
      relist_count, heating, heating_raw, heating_evidence, insulation, insulation_evidence,
      reconstructed, reconstruction_year, reconstruction_evidence, building_condition,
      building_condition_raw, energy_class, energy_class_evidence, sold_before_tracking
      """;

  private static final String LOCATION =
      "case when cast(:lon as double precision) is null then null"
          + " else ST_SetSRID(ST_MakePoint(:lon, :lat), 4326)::geography end";

  private final JdbcClient jdbc;

  public ListingRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** The listing, locked for update. */
  Optional<StoredListing> lock(String source, String externalId) {
    return jdbc.sql(
            "select "
                + COLUMNS
                + " from listing where source = :source and external_id = :externalId for update")
        .param("source", source)
        .param("externalId", externalId)
        .query(ListingRepository::map)
        .optional();
  }

  /** The listing, locked for update. */
  Optional<StoredListing> lock(long id) {
    return jdbc.sql("select " + COLUMNS + " from listing where id = :id for update")
        .param("id", id)
        .query(ListingRepository::map)
        .optional();
  }

  /**
   * Inserts the listing unless (source, external_id) exists.
   *
   * @return the new id, or empty if a row already existed (a concurrent insert)
   */
  Optional<Long> insertIfAbsent(StoredListing l) {
    String sql =
        """
        insert into listing (source, external_id, url, partition_key, property_type,
          property_subtype, title, disposition, floor_np, floors_total, underground_floors,
          top_floor, top_floor_evidence, usable_area_m2, land_area_m2, locality_text, city,
          district, region, postcode, location, agency_name, agency_ref, seller_kind,
          seller_group_hash, price_czk, price_on_request, price_note, status, reserved,
          first_seen_at, last_seen_at, missing_since, missing_complete_runs, removed_at,
          removal_evidence, source_created_at, expires_at, detail_fetched_at, last_detail_status,
          relist_count, heating, heating_raw, heating_evidence, insulation, insulation_evidence,
          reconstructed, reconstruction_year, reconstruction_evidence, building_condition,
          building_condition_raw, energy_class, energy_class_evidence, sold_before_tracking)
        values (:source, :externalId, :url, :partitionKey, :propertyType,
          :propertySubtype, :title, :disposition, :floorNp, :floorsTotal, :undergroundFloors,
          :topFloor, :topFloorEvidence, :usableAreaM2, :landAreaM2, :localityText, :city,
          :district, :region, :postcode, LOCATION, :agencyName, :agencyRef, :sellerKind,
          :sellerGroupHash, :priceCzk, :priceOnRequest, :priceNote, :status, :reserved,
          :firstSeenAt, :lastSeenAt, :missingSince, :missingCompleteRuns, :removedAt,
          :removalEvidence, :sourceCreatedAt, :expiresAt, :detailFetchedAt, :lastDetailStatus,
          :relistCount, cast(:heating as text[]), :heatingRaw, :heatingEvidence, :insulation,
          :insulationEvidence, :reconstructed, :reconstructionYear, :reconstructionEvidence,
          :buildingCondition, :buildingConditionRaw, :energyClass, :energyClassEvidence,
          :soldBeforeTracking)
        on conflict (source, external_id) do nothing
        returning id
        """
            .replace("LOCATION", LOCATION);
    return jdbc.sql(sql).paramSource(params(l)).query(Long.class).optional();
  }

  /**
   * Writes every column of the listing (by id) and, for the transitions the "Changes" page shows, a
   * {@code listing_event} row at {@code now} (V12): reserved on or off, REMOVED, SOLD_CONFIRMED,
   * and a seen-again relist ({@code relist_count} up). The stored row is compared with the new one,
   * so every caller that changes these columns records the change.
   */
  void update(StoredListing l, Instant now) {
    recordEvents(l, now);
    String sql =
        """
        update listing set url = :url, partition_key = :partitionKey,
          property_type = :propertyType, property_subtype = :propertySubtype, title = :title,
          disposition = :disposition, floor_np = :floorNp, floors_total = :floorsTotal,
          underground_floors = :undergroundFloors, top_floor = :topFloor,
          top_floor_evidence = :topFloorEvidence, usable_area_m2 = :usableAreaM2,
          land_area_m2 = :landAreaM2, locality_text = :localityText, city = :city,
          district = :district, region = :region, postcode = :postcode, location = LOCATION,
          agency_name = :agencyName, agency_ref = :agencyRef, seller_kind = :sellerKind,
          seller_group_hash = :sellerGroupHash, price_czk = :priceCzk,
          price_on_request = :priceOnRequest, price_note = :priceNote, status = :status,
          reserved = :reserved, first_seen_at = :firstSeenAt, last_seen_at = :lastSeenAt,
          missing_since = :missingSince, missing_complete_runs = :missingCompleteRuns,
          removed_at = :removedAt, removal_evidence = :removalEvidence,
          source_created_at = :sourceCreatedAt, expires_at = :expiresAt,
          detail_fetched_at = :detailFetchedAt, last_detail_status = :lastDetailStatus,
          relist_count = :relistCount, heating = cast(:heating as text[]),
          heating_raw = :heatingRaw, heating_evidence = :heatingEvidence,
          insulation = :insulation, insulation_evidence = :insulationEvidence,
          reconstructed = :reconstructed, reconstruction_year = :reconstructionYear,
          reconstruction_evidence = :reconstructionEvidence,
          building_condition = :buildingCondition,
          building_condition_raw = :buildingConditionRaw, energy_class = :energyClass,
          energy_class_evidence = :energyClassEvidence,
          sold_before_tracking = :soldBeforeTracking
        where id = :id
        """
            .replace("LOCATION", LOCATION);
    MapSqlParameterSource p = params(l);
    p.addValue("id", l.id, Types.BIGINT);
    jdbc.sql(sql).paramSource(p).update();
  }

  private void recordEvents(StoredListing l, Instant now) {
    jdbc.sql("select status, reserved, relist_count from listing where id = :id")
        .param("id", l.id)
        .query(
            (RowCallbackHandler)
                rs -> {
                  String oldStatus = rs.getString("status");
                  boolean oldReserved = rs.getBoolean("reserved");
                  int oldRelists = rs.getInt("relist_count");
                  if (l.reserved != oldReserved) {
                    insertEvent(l.id, now, l.reserved ? "RESERVED" : "UNRESERVED", null, null);
                  }
                  if (!l.status.equals(oldStatus)) {
                    if ("REMOVED".equals(l.status)) {
                      insertEvent(l.id, now, "REMOVED", oldStatus, l.removalEvidence);
                    } else if ("SOLD_CONFIRMED".equals(l.status)) {
                      insertEvent(l.id, now, "SOLD_CONFIRMED", oldStatus, l.removalEvidence);
                    }
                  }
                  if (l.relistCount > oldRelists) {
                    insertEvent(l.id, now, "RELISTED", oldStatus, l.status);
                  }
                });
  }

  private void insertEvent(
      long listingId, Instant at, String kind, String oldValue, String newValue) {
    jdbc.sql(
            """
            insert into listing_event (listing_id, occurred_at, kind, old_value, new_value)
            values (:id, :at, :kind, :old, :new)
            """)
        .param("id", listingId)
        .param("at", ts(at), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("kind", kind)
        .param("old", oldValue)
        .param("new", newValue)
        .update();
  }

  /** Adds a price observation (a second one at the same instant replaces the first). */
  void insertPrice(long listingId, Instant observedAt, Long czk, boolean onRequest) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("id", listingId, Types.BIGINT);
    p.addValue("at", ts(observedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("czk", czk, Types.BIGINT);
    p.addValue("onRequest", onRequest, Types.BOOLEAN);
    jdbc.sql(
            """
            insert into listing_price (listing_id, observed_at, price_czk, price_on_request)
            values (:id, :at, :czk, :onRequest)
            on conflict (listing_id, observed_at) do update
              set price_czk = excluded.price_czk, price_on_request = excluded.price_on_request
            """)
        .paramSource(p)
        .update();
  }

  /**
   * Upserts the last detail payload. A null payload or description keeps the stored one (a new row
   * gets {@code '{}'}).
   */
  void upsertDetail(long listingId, Instant fetchedAt, String payloadJson, String description) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("id", listingId, Types.BIGINT);
    p.addValue("at", ts(fetchedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("payload", payloadJson, Types.VARCHAR);
    p.addValue("description", description, Types.VARCHAR);
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload, description_text)
            values (:id, :at, coalesce(cast(:payload as jsonb), '{}'::jsonb), :description)
            on conflict (listing_id) do update
              set fetched_at = excluded.fetched_at,
                  payload = coalesce(cast(:payload as jsonb), listing_detail.payload),
                  description_text = coalesce(excluded.description_text,
                                              listing_detail.description_text)
            """)
        .paramSource(p)
        .update();
  }

  /** A stored detail: the payload as JSON text and the description. */
  record StoredDetail(String payload, String description) {}

  /** The stored detail of a listing, if any. */
  Optional<StoredDetail> storedDetail(long listingId) {
    return jdbc.sql(
            "select payload::text as payload, description_text from listing_detail"
                + " where listing_id = :id")
        .param("id", listingId)
        .query(
            (rs, n) -> new StoredDetail(rs.getString("payload"), rs.getString("description_text")))
        .optional();
  }

  /** Ids of the listings of {@code source} that have a stored detail, in id order. */
  List<Long> listingsWithDetail(String source) {
    return jdbc.sql(
            """
            select l.id from listing l join listing_detail d on d.listing_id = l.id
            where l.source = :source order by l.id
            """)
        .param("source", source)
        .query(Long.class)
        .list();
  }

  /** The stored description of a listing, if any. */
  Optional<String> description(long listingId) {
    return jdbc.sql("select description_text from listing_detail where listing_id = :id")
        .param("id", listingId)
        .query(String.class)
        .optional();
  }

  /**
   * Lifecycle rule 5: ACTIVE listings of the partition not seen since {@code runStartedAt} become
   * MISSING; every ACTIVE or MISSING one not seen gets {@code missing_complete_runs + 1}.
   *
   * @return {newly MISSING, incremented}
   */
  int[] markMissing(String source, String partitionKey, Instant runStartedAt, Instant now) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("source", source, Types.VARCHAR);
    p.addValue("partition", partitionKey, Types.VARCHAR);
    p.addValue("start", ts(runStartedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("now", ts(now), Types.TIMESTAMP_WITH_TIMEZONE);
    int missing =
        jdbc.sql(
                """
                update listing set status = 'MISSING', missing_since = :now
                where source = :source and partition_key = :partition and status = 'ACTIVE'
                  and last_seen_at < :start
                """)
            .paramSource(p)
            .update();
    int incremented =
        jdbc.sql(
                """
                update listing set missing_complete_runs = missing_complete_runs + 1
                where source = :source and partition_key = :partition
                  and status in ('ACTIVE', 'MISSING') and last_seen_at < :start
                """)
            .paramSource(p)
            .update();
    return new int[] {missing, incremented};
  }

  /** ACTIVE listings of the partition. */
  int activeCount(String source, String partitionKey) {
    return jdbc.sql(
            """
            select count(*) from listing
            where source = :source and partition_key = :partition and status = 'ACTIVE'
            """)
        .param("source", source)
        .param("partition", partitionKey)
        .query(Integer.class)
        .single();
  }

  /**
   * Lifecycle rule 9: after a COMPLETE RECONCILE run, ACTIVE listings of the partition it did not
   * see are reserved, those it saw are not. Only listings seen since the start of the latest
   * COMPLETE FULL run of the partition can be reserved (FIX-B): one that the full list no longer
   * shows was withdrawn, not reserved, even while no COMPLETE run has marked it MISSING yet.
   *
   * @return {set reserved, cleared}
   */
  int[] reconcileReserved(String source, String partitionKey, Instant runStartedAt, Instant now) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("source", source, Types.VARCHAR);
    p.addValue("partition", partitionKey, Types.VARCHAR);
    p.addValue("start", ts(runStartedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("now", ts(now), Types.TIMESTAMP_WITH_TIMEZONE);
    int reserved =
        jdbc.sql(
                """
                with changed as (
                  update listing set reserved = true
                  where source = :source and partition_key = :partition and status = 'ACTIVE'
                    and last_seen_at < :start and not reserved
                    and last_seen_at >= (
                      select max(r.started_at) from crawl_run r
                      where r.source = :source and r.partition = :partition and r.kind = 'FULL'
                        and r.status = 'COMPLETE')
                  returning id)
                insert into listing_event (listing_id, occurred_at, kind)
                select id, :now, 'RESERVED' from changed
                """)
            .paramSource(p)
            .update();
    int cleared =
        jdbc.sql(
                """
                with changed as (
                  update listing set reserved = false
                  where source = :source and partition_key = :partition and status = 'ACTIVE'
                    and last_seen_at >= :start and reserved
                  returning id)
                insert into listing_event (listing_id, occurred_at, kind)
                select id, :now, 'UNRESERVED' from changed
                """)
            .paramSource(p)
            .update();
    return new int[] {reserved, cleared};
  }

  /**
   * Lifecycle rule 6, in four tiers, up to {@code limit} in all:
   *
   * <ol>
   *   <li>MISSING listings (verification), oldest {@code missing_since} first.
   *   <li>Never detail-fetched ACTIVE listings that match the interest profile of their type
   *       (FEAT): an {@code interest_profile} row exists for the type and the price is at most its
   *       {@code max_price_czk} (no limit when null) or on request. Houses before flats, newest
   *       first.
   *   <li>The other never detail-fetched ACTIVE listings round-robin across partitions: the newest
   *       of each partition, then the second newest of each, and so on (partitions of one round in
   *       {@code partition_key} order, so SALE/FLAT before SALE/HOUSE).
   *   <li>Once each, the renewed ones (INT, bazos CCR-1): ACTIVE listings whose {@code expires_at}
   *       has passed, that a crawl saw after it, and whose last detail is older than it; the detail
   *       refreshes {@code expires_at}. Oldest expiry first. Not a listing whose page is no sale
   *       ({@code last_detail_status = 'NOT_SALE'}, FIX-D): its fetch is recorded, so the never
   *       fetched tiers skip it too.
   * </ol>
   *
   * In tiers 1 to 3 plots (LAND) come after every flat and house, whatever their tier: a day with
   * ~1,000 new plots must not delay the details of new flats and houses. MISSING plots keep the
   * MISSING priority.
   *
   * <p>Newest = {@code source_created_at} desc (nulls last), then {@code first_seen_at} desc. Only
   * crawl-covered listings ({@code partition_key} set).
   */
  List<ListingRef> detailQueue(String source, Instant now, int limit) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("source", source, Types.VARCHAR);
    p.addValue("now", ts(now), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("limit", Math.max(0, limit), Types.INTEGER);
    return jdbc.sql(
            """
            select id, external_id, url, property_type from (
              select id, external_id, url, property_type, partition_key, missing_since,
                detail_fetched_at, first_seen_at, source_created_at, expires_at, tier,
                row_number() over (
                  partition by tier, partition_key
                  order by source_created_at desc nulls last, first_seen_at desc, id desc
                ) as turn
              from (
                select l.*,
                  case when status = 'MISSING' then 0
                       when detail_fetched_at is null and exists (
                         select 1 from interest_profile ip
                         where ip.property_type = l.property_type
                           and (ip.max_price_czk is null or l.price_on_request
                                or l.price_czk <= ip.max_price_czk)
                           and (ip.min_price_czk is null or l.price_on_request
                                or l.price_czk >= ip.min_price_czk)) then 1
                       when detail_fetched_at is null then 2
                       else 3 end as tier
                from listing l
                where source = :source and partition_key is not null
                  and (status = 'MISSING'
                       or (status = 'ACTIVE' and detail_fetched_at is null)
                       or (status = 'ACTIVE' and expires_at <= :now
                           and last_seen_at > expires_at and detail_fetched_at <= expires_at
                           and last_detail_status is distinct from 'NOT_SALE'))
              ) c
            ) q
            order by
              case when tier > 0 and property_type = 'LAND' then 1 else 0 end,
              tier,
              case when tier = 0 then missing_since end asc nulls last,
              case when tier = 0 then detail_fetched_at end asc nulls first,
              case when tier = 0 then first_seen_at end desc,
              case when tier = 0 then id end desc,
              case when tier = 1 and property_type = 'HOUSE' then 0 else 1 end,
              case when tier = 1 then source_created_at end desc nulls last,
              case when tier = 1 then first_seen_at end desc,
              case when tier = 1 then id end desc,
              case when tier = 3 then expires_at end asc,
              turn,
              partition_key
            limit :limit
            """)
        .paramSource(p)
        .query((rs, n) ->
            new ListingRef(
                rs.getLong("id"),
                rs.getString("external_id"),
                rs.getString("url"),
                PropertyType.valueOf(rs.getString("property_type"))))
        .list();
  }

  // ---------------------------------------------------------------------------------------------

  private static MapSqlParameterSource params(StoredListing l) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("source", l.source, Types.VARCHAR);
    p.addValue("externalId", l.externalId, Types.VARCHAR);
    p.addValue("url", l.url, Types.VARCHAR);
    p.addValue("partitionKey", l.partitionKey, Types.VARCHAR);
    p.addValue("propertyType", l.propertyType, Types.VARCHAR);
    p.addValue("propertySubtype", l.propertySubtype, Types.VARCHAR);
    p.addValue("title", l.title, Types.VARCHAR);
    p.addValue("disposition", l.disposition, Types.VARCHAR);
    p.addValue("floorNp", l.floorNp, Types.INTEGER);
    p.addValue("floorsTotal", l.floorsTotal, Types.INTEGER);
    p.addValue("undergroundFloors", l.undergroundFloors, Types.INTEGER);
    p.addValue("topFloor", l.topFloor, Types.VARCHAR);
    p.addValue("topFloorEvidence", l.topFloorEvidence, Types.VARCHAR);
    p.addValue("usableAreaM2", l.usableAreaM2, Types.NUMERIC);
    p.addValue("landAreaM2", l.landAreaM2, Types.NUMERIC);
    p.addValue("localityText", l.localityText, Types.VARCHAR);
    p.addValue("city", l.city, Types.VARCHAR);
    p.addValue("district", l.district, Types.VARCHAR);
    p.addValue("region", l.region, Types.VARCHAR);
    p.addValue("postcode", l.postcode, Types.VARCHAR);
    p.addValue("lat", l.lat, Types.DOUBLE);
    p.addValue("lon", l.lon, Types.DOUBLE);
    p.addValue("agencyName", l.agencyName, Types.VARCHAR);
    p.addValue("agencyRef", l.agencyRef, Types.VARCHAR);
    p.addValue("sellerKind", l.sellerKind, Types.VARCHAR);
    p.addValue("sellerGroupHash", l.sellerGroupHash, Types.VARCHAR);
    p.addValue("priceCzk", l.priceCzk, Types.BIGINT);
    p.addValue("priceOnRequest", l.priceOnRequest, Types.BOOLEAN);
    p.addValue("priceNote", l.priceNote, Types.VARCHAR);
    p.addValue("status", l.status, Types.VARCHAR);
    p.addValue("reserved", l.reserved, Types.BOOLEAN);
    p.addValue("firstSeenAt", ts(l.firstSeenAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("lastSeenAt", ts(l.lastSeenAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("missingSince", ts(l.missingSince), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("missingCompleteRuns", l.missingCompleteRuns, Types.INTEGER);
    p.addValue("removedAt", ts(l.removedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("removalEvidence", l.removalEvidence, Types.VARCHAR);
    p.addValue("sourceCreatedAt", ts(l.sourceCreatedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("expiresAt", ts(l.expiresAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("detailFetchedAt", ts(l.detailFetchedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("lastDetailStatus", l.lastDetailStatus, Types.VARCHAR);
    p.addValue("relistCount", l.relistCount, Types.INTEGER);
    p.addValue("heating", textArray(l.heating), Types.VARCHAR);
    p.addValue("heatingRaw", l.heatingRaw, Types.VARCHAR);
    p.addValue("heatingEvidence", l.heatingEvidence, Types.VARCHAR);
    p.addValue("insulation", l.insulation, Types.VARCHAR);
    p.addValue("insulationEvidence", l.insulationEvidence, Types.VARCHAR);
    p.addValue("reconstructed", l.reconstructed, Types.VARCHAR);
    p.addValue("reconstructionYear", l.reconstructionYear, Types.INTEGER);
    p.addValue("reconstructionEvidence", l.reconstructionEvidence, Types.VARCHAR);
    p.addValue("buildingCondition", l.buildingCondition, Types.VARCHAR);
    p.addValue("buildingConditionRaw", l.buildingConditionRaw, Types.VARCHAR);
    p.addValue("energyClass", l.energyClass, Types.VARCHAR);
    p.addValue("energyClassEvidence", l.energyClassEvidence, Types.VARCHAR);
    p.addValue("soldBeforeTracking", l.soldBeforeTracking, Types.BOOLEAN);
    return p;
  }

  private static StoredListing map(ResultSet rs, int rowNum) throws SQLException {
    StoredListing l = new StoredListing();
    l.id = rs.getLong("id");
    l.source = rs.getString("source");
    l.externalId = rs.getString("external_id");
    l.url = rs.getString("url");
    l.partitionKey = rs.getString("partition_key");
    l.propertyType = rs.getString("property_type");
    l.propertySubtype = rs.getString("property_subtype");
    l.title = rs.getString("title");
    l.disposition = rs.getString("disposition");
    l.floorNp = rs.getObject("floor_np", Integer.class);
    l.floorsTotal = rs.getObject("floors_total", Integer.class);
    l.undergroundFloors = rs.getObject("underground_floors", Integer.class);
    l.topFloor = rs.getString("top_floor");
    l.topFloorEvidence = rs.getString("top_floor_evidence");
    l.usableAreaM2 = rs.getBigDecimal("usable_area_m2");
    l.landAreaM2 = rs.getBigDecimal("land_area_m2");
    l.localityText = rs.getString("locality_text");
    l.city = rs.getString("city");
    l.district = rs.getString("district");
    l.region = rs.getString("region");
    l.postcode = rs.getString("postcode");
    l.lat = rs.getObject("lat", Double.class);
    l.lon = rs.getObject("lon", Double.class);
    l.agencyName = rs.getString("agency_name");
    l.agencyRef = rs.getString("agency_ref");
    l.sellerKind = rs.getString("seller_kind");
    l.sellerGroupHash = rs.getString("seller_group_hash");
    l.priceCzk = rs.getObject("price_czk", Long.class);
    l.priceOnRequest = rs.getBoolean("price_on_request");
    l.priceNote = rs.getString("price_note");
    l.status = rs.getString("status");
    l.reserved = rs.getBoolean("reserved");
    l.firstSeenAt = instant(rs, "first_seen_at");
    l.lastSeenAt = instant(rs, "last_seen_at");
    l.missingSince = instant(rs, "missing_since");
    l.missingCompleteRuns = rs.getInt("missing_complete_runs");
    l.removedAt = instant(rs, "removed_at");
    l.removalEvidence = rs.getString("removal_evidence");
    l.sourceCreatedAt = instant(rs, "source_created_at");
    l.expiresAt = instant(rs, "expires_at");
    l.detailFetchedAt = instant(rs, "detail_fetched_at");
    l.lastDetailStatus = rs.getString("last_detail_status");
    l.relistCount = rs.getInt("relist_count");
    java.sql.Array heating = rs.getArray("heating");
    l.heating = heating == null ? null : List.of((String[]) heating.getArray());
    l.heatingRaw = rs.getString("heating_raw");
    l.heatingEvidence = rs.getString("heating_evidence");
    l.insulation = rs.getString("insulation");
    l.insulationEvidence = rs.getString("insulation_evidence");
    l.reconstructed = rs.getString("reconstructed");
    l.reconstructionYear = rs.getObject("reconstruction_year", Integer.class);
    l.reconstructionEvidence = rs.getString("reconstruction_evidence");
    l.buildingCondition = rs.getString("building_condition");
    l.buildingConditionRaw = rs.getString("building_condition_raw");
    l.energyClass = rs.getString("energy_class");
    l.energyClassEvidence = rs.getString("energy_class_evidence");
    l.soldBeforeTracking = rs.getBoolean("sold_before_tracking");
    return l;
  }

  /**
   * A text array literal ({@code {GAS,ELECTRIC}}) for {@code cast(:x as text[])}; the values are
   * enum names, so they need no quoting. Null stays null.
   */
  private static String textArray(List<String> values) {
    return values == null ? null : "{" + String.join(",", values) + "}";
  }

  static OffsetDateTime ts(Instant instant) {
    return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
  }

  static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
  }
}
