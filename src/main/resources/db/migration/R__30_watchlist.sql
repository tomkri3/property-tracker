-- R__30: the watchlist view (package IW). Repeatable: Flyway reapplies it whenever it changes.
-- Rules (docs/CONTRACTS.md section 5): a view selects only from tables, never from another view;
-- drop + create so the file can change; no grants and no role names here.
-- The columns are fixed by CONTRACTS.md 5.3: columns 1-33 are those of v_interest_listings
-- (R__20, same names, types, order and definitions), then the watchlist columns 34-41, then the
-- building features 42-48 (FEAT; columns 34-40 of v_interest_listings), then property_id and
-- relisted 49-50 (P2-A, V7; columns 41-42 of v_interest_listings).

-- ---------------------------------------------------------------------------------------------
-- v_watchlist: one row per watchlist row with active = true, whatever the listing's status.
--   price_points: number of listing_price rows.
--   last_checked_at: greatest(last_seen_at, detail_fetched_at), the last time a crawl or a detail
--   fetch (watchlist refresher, detail queue) saw the listing.
-- ---------------------------------------------------------------------------------------------
drop view if exists v_watchlist;
create view v_watchlist as
select
  l.id                                   as listing_id,
  l.source,
  l.external_id,
  l.url,
  l.title,
  l.property_type,
  l.property_subtype,
  l.disposition,
  l.usable_area_m2,
  l.land_area_m2,
  l.locality_text,
  l.city,
  l.district,
  ST_Y(l.location::geometry)             as lat,
  ST_X(l.location::geometry)             as lon,
  l.price_czk,
  l.price_on_request,
  l.price_note,
  case when l.price_czk is not null and l.property_type = 'LAND' and l.land_area_m2 > 0
       then round(l.price_czk / l.land_area_m2)
       when l.price_czk is not null and l.property_type <> 'LAND' and l.usable_area_m2 > 0
       then round(l.price_czk / l.usable_area_m2)
  end                                    as price_per_m2,
  fp.price_czk                           as first_price_czk,
  case when l.price_czk is not null and fp.price_czk > 0
       then round(100.0 * (l.price_czk - fp.price_czk) / fp.price_czk, 1)
  end                                    as price_change_pct,
  l.top_floor,
  l.floor_np,
  l.floors_total,
  l.status,
  l.reserved,
  l.seller_kind,
  l.agency_name,
  l.first_seen_at,
  l.last_seen_at,
  l.source_created_at,
  case when not l.sold_before_tracking
       then greatest(0, (coalesce(l.removed_at, now()) at time zone 'Europe/Prague')::date
                        - (l.first_seen_at at time zone 'Europe/Prague')::date)
  end                                    as days_on_market,
  array_remove(array[
    case when l.price_on_request then 'PRICE_ON_REQUEST' end,
    case when l.price_czk is null and not l.price_on_request then 'PRICE_UNKNOWN' end,
    case when l.price_czk < fp.price_czk then 'PRICE_DROP' end,
    case when l.property_type = 'FLAT' and coalesce(l.top_floor, 'UNKNOWN') = 'UNKNOWN'
         then 'FLOOR_UNKNOWN' end,
    case when l.usable_area_m2 is null and l.property_type <> 'LAND' then 'AREA_UNKNOWN' end,
    case when l.property_type in ('HOUSE', 'LAND') and l.land_area_m2 is null then 'LAND_UNKNOWN' end,
    case when l.property_type = 'LAND' and l.property_subtype is null then 'KIND_UNKNOWN' end,
    case when l.property_type = 'FLAT' and l.disposition is null then 'DISPOSITION_UNKNOWN' end,
    case when l.district is null then 'DISTRICT_UNKNOWN' end,
    case when l.reserved then 'RESERVED' end,
    case when l.status = 'MISSING' then 'MISSING' end
  ]::text[], null)                       as flags,
  l.removed_at,
  l.removal_evidence,
  l.last_detail_status,
  (select count(*) from listing_price c where c.listing_id = l.id)::integer
                                         as price_points,
  w.added_at,
  w.added_via,
  w.note,
  greatest(l.last_seen_at, l.detail_fetched_at)
                                         as last_checked_at,
  l.heating,
  l.heating_raw,
  l.insulation,
  l.reconstructed,
  l.reconstruction_year,
  l.building_condition,
  l.energy_class,
  l.property_id,
  (l.relisted_at is not null and l.status in ('REMOVED', 'SOLD_CONFIRMED'))
                                         as relisted
from watchlist w
join listing l on l.id = w.listing_id
left join lateral (
  select p.price_czk
  from listing_price p
  where p.listing_id = l.id and p.price_czk is not null
  order by p.observed_at asc
  limit 1
) fp on true
where w.active;

comment on view v_watchlist is
  'Actively watched listings (any status) with price summary, flags and the watchlist entry.';
