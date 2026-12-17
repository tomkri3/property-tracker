-- R__20: the interest filter view (package IW). Repeatable: Flyway reapplies it whenever it changes.
-- Rules (docs/CONTRACTS.md section 5): a view selects only from tables, never from another view;
-- drop + create so the file can change; no grants and no role names here.
-- The columns are fixed by CONTRACTS.md 5.2; v_watchlist (R__30) repeats columns 1-33 verbatim and
-- ends with the building features 34-40 (FEAT; new columns only ever go at the end), then
-- property_id and relisted (P2-A, V7: the listing's property; relisted is true only for a
-- REMOVED / SOLD_CONFIRMED listing with relisted_at, so always false in this view).

-- ---------------------------------------------------------------------------------------------
-- v_interest_listings: ACTIVE or MISSING listings that match the interest_profile row of their
-- property type (seeded from INTEREST_* on startup). A null or empty profile value is no limit, and
-- an unknown listing value never excludes a row; it shows up in flags instead:
--   min_price_czk <= price <= max_price_czk (price on request and unknown prices kept, flagged),
--   usable_area_m2 >= min_area_m2, land_area_m2 >= min_land_m2,
--   disposition = any(dispositions), district = any(districts),
--   plots (LAND): only building plots (property_subtype stavebni) and plots of unknown kind (null,
--   flagged KIND_UNKNOWN); property_subtype ostatni (field, meadow, forest ...) is left out,
--   flats with top_floor_only: top_floor = YES, plus UNKNOWN/null if include_unknown_floor.
-- Listings no crawl covers (partition_key null, added through the watchlist) only while they are
-- actively watched (INT), so a deleted watchlist entry or a one-off URL does not stay "of interest".
-- A listing whose detail page turned out to be no sale (last_detail_status NOT_SALE, a rental filed
-- under sales) is left out (FIX-D).
-- Computed columns and flags as defined in CONTRACTS.md 5.1.
-- ---------------------------------------------------------------------------------------------
drop view if exists v_interest_listings;
create view v_interest_listings as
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
from listing l
join interest_profile ip on ip.property_type = l.property_type
left join lateral (
  select p.price_czk
  from listing_price p
  where p.listing_id = l.id and p.price_czk is not null
  order by p.observed_at asc
  limit 1
) fp on true
where l.status in ('ACTIVE', 'MISSING')
  and l.last_detail_status is distinct from 'NOT_SALE'
  and (l.partition_key is not null
       or exists (select 1 from watchlist w where w.listing_id = l.id and w.active))
  and (ip.max_price_czk is null or l.price_czk is null or l.price_czk <= ip.max_price_czk)
  and (ip.min_price_czk is null or l.price_czk is null or l.price_czk >= ip.min_price_czk)
  and (ip.min_area_m2 is null or l.usable_area_m2 is null or l.usable_area_m2 >= ip.min_area_m2)
  and (ip.min_land_m2 is null or l.land_area_m2 is null or l.land_area_m2 >= ip.min_land_m2)
  and (coalesce(cardinality(ip.dispositions), 0) = 0 or l.disposition is null
       or l.disposition = any(ip.dispositions))
  and (coalesce(cardinality(ip.districts), 0) = 0 or l.district is null
       or l.district = any(ip.districts))
  and (l.property_type <> 'LAND' or l.property_subtype is null or l.property_subtype = 'stavebni')
  and (l.property_type <> 'FLAT' or not ip.top_floor_only or l.top_floor = 'YES'
       or (ip.include_unknown_floor and coalesce(l.top_floor, 'UNKNOWN') = 'UNKNOWN'));

comment on view v_interest_listings is
  'ACTIVE/MISSING listings matching interest_profile (INTEREST_*); unknown values are kept and flagged.';
