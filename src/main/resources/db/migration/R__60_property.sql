-- R__60: property views (package P2-A). Repeatable: Flyway reapplies it whenever it changes.
-- Rules (docs/CONTRACTS.md section 5): a view selects only from tables, never from another view;
-- create or replace (new columns only at the end; the views are never dropped, others may select
-- from their columns); no grants and no role names here.
-- The columns of v_property are frozen by docs/PHASE2.md ("Frozen interface between A and C/D");
-- v_interest_properties has exactly the same columns. New columns only ever go at the end.

-- ---------------------------------------------------------------------------------------------
-- v_property: one row per property (listings with the same listing.property_id).
--   Listing order ("priority"): active listings (ACTIVE, MISSING) first, then listings with an
--   exact location (property_match.approximate_location false), then those with a fetched
--   detail, then the most recently seen, then the lowest id.
--   disposition … district, top_floor … energy_class: the first known value in priority order
--     (top_floor, insulation and reconstructed prefer YES/NO to UNKNOWN); lat/lon: the first exact
--     location, else an approximate one.
--   listing_count / active_listing_count: all listings / ACTIVE or MISSING ones.
--   sources: the distinct sources, sorted.
--   best_price_czk / max_price_czk: lowest / highest current asking price of the active listings;
--     of all listings when none is active.
--   price_on_request: no price among those listings and at least one says "on request".
--   status: ACTIVE when a listing is ACTIVE or MISSING (an active listing beats an older sale:
--     a RE/MAX card sold before tracking has no sale date); else SOLD_CONFIRMED when a listing is;
--     else REMOVED.
--   probably_sold (column 27): status is REMOVED, i.e. every sale listing is gone and none is
--     sold-confirmed. A relist elsewhere earlier does not exclude it (relisted is information).
--   sold_confirmed_at (28): the latest removed_at of a SOLD_CONFIRMED listing that is not
--     sold_before_tracking (a real sale date), else null.
--   Only flat, house and land (plot) listings that are sales count; a NOT_SALE listing, and a watchlist-only
--   listing (partition_key null) without an active watchlist entry, are left out of the view.
--   match_confidence: the weakest link, min(property_match.confidence) of the listings that
--     joined the property (not its ANCHOR); null for a property with one listing.
--   relisted: a REMOVED / SOLD_CONFIRMED listing of the property was relisted (relisted_at).
-- ---------------------------------------------------------------------------------------------
create or replace view v_property as
with r as (
  select
    l.*,
    coalesce(pm.approximate_location, false)                         as approx,
    pm.rule,
    pm.confidence,
    l.status in ('ACTIVE', 'MISSING')                                as is_active,
    row_number() over (
      partition by l.property_id
      order by l.status not in ('ACTIVE', 'MISSING'), coalesce(pm.approximate_location, false),
               l.detail_fetched_at is null, l.last_seen_at desc, l.id)
                                                                     as prio
  from listing l
  left join property_match pm on pm.listing_id = l.id
  where l.property_id is not null
    and l.property_type in ('FLAT', 'HOUSE', 'LAND')
    and l.last_detail_status is distinct from 'NOT_SALE'
    and (l.partition_key is not null
         or exists (select 1 from watchlist w where w.listing_id = l.id and w.active))
),
m as (
  select
    r.property_id,
    r.source,
    r.property_type,
    r.price_czk,
    r.price_on_request,
    r.first_seen_at,
    r.last_seen_at,
    r.rule,
    r.confidence,
    r.is_active,
    r.status = 'SOLD_CONFIRMED'                                      as is_sold,
    r.sold_before_tracking,
    r.removed_at,
    r.relisted_at is not null and r.status in ('REMOVED', 'SOLD_CONFIRMED')
                                                                     as is_relisted,
    first_value(r.disposition) over (partition by r.property_id
      order by r.disposition is null, r.prio)                        as f_disposition,
    first_value(r.usable_area_m2) over (partition by r.property_id
      order by r.usable_area_m2 is null, r.prio)                     as f_usable_area_m2,
    first_value(r.land_area_m2) over (partition by r.property_id
      order by r.land_area_m2 is null, r.prio)                       as f_land_area_m2,
    first_value(r.city) over (partition by r.property_id
      order by r.city is null, r.prio)                               as f_city,
    first_value(r.district) over (partition by r.property_id
      order by r.district is null, r.prio)                           as f_district,
    first_value(ST_Y(r.location::geometry)) over (partition by r.property_id
      order by r.location is null, r.approx, r.prio)                 as f_lat,
    first_value(ST_X(r.location::geometry)) over (partition by r.property_id
      order by r.location is null, r.approx, r.prio)                 as f_lon,
    first_value(r.top_floor) over (partition by r.property_id
      order by r.top_floor is null, r.top_floor = 'UNKNOWN', r.prio) as f_top_floor,
    first_value(r.heating) over (partition by r.property_id
      order by r.heating is null, r.prio)                            as f_heating,
    first_value(r.insulation) over (partition by r.property_id
      order by r.insulation is null, r.insulation = 'UNKNOWN', r.prio)
                                                                     as f_insulation,
    first_value(r.reconstructed) over (partition by r.property_id
      order by r.reconstructed is null, r.reconstructed = 'UNKNOWN', r.prio)
                                                                     as f_reconstructed,
    first_value(r.reconstruction_year) over (partition by r.property_id
      order by r.reconstruction_year is null, r.prio)                as f_reconstruction_year,
    first_value(r.energy_class) over (partition by r.property_id
      order by r.energy_class is null, r.prio)                       as f_energy_class
  from r
)
select
  m.property_id,
  min(m.property_type)                                               as property_type,
  min(m.f_disposition)                                               as disposition,
  min(m.f_usable_area_m2)                                            as usable_area_m2,
  min(m.f_land_area_m2)                                              as land_area_m2,
  min(m.f_city)                                                      as city,
  min(m.f_district)                                                  as district,
  min(m.f_lat)                                                       as lat,
  min(m.f_lon)                                                       as lon,
  count(*)::integer                                                  as listing_count,
  (count(*) filter (where m.is_active))::integer                     as active_listing_count,
  array_agg(distinct m.source order by m.source)                     as sources,
  case when bool_or(m.is_active) then min(m.price_czk) filter (where m.is_active)
       else min(m.price_czk) end                                     as best_price_czk,
  case when bool_or(m.is_active) then max(m.price_czk) filter (where m.is_active)
       else max(m.price_czk) end                                     as max_price_czk,
  case when bool_or(m.is_active)
       then min(m.price_czk) filter (where m.is_active) is null
            and coalesce(bool_or(m.price_on_request) filter (where m.is_active), false)
       else min(m.price_czk) is null and bool_or(m.price_on_request) end
                                                                     as price_on_request,
  min(m.first_seen_at)                                               as first_seen_at,
  max(m.last_seen_at)                                                as last_seen_at,
  case when bool_or(m.is_active) then 'ACTIVE'
       when bool_or(m.is_sold) then 'SOLD_CONFIRMED'
       else 'REMOVED' end                                            as status,
  min(m.f_top_floor)                                                 as top_floor,
  min(m.f_heating)                                                   as heating,
  min(m.f_insulation)                                                as insulation,
  min(m.f_reconstructed)                                             as reconstructed,
  min(m.f_reconstruction_year)                                       as reconstruction_year,
  min(m.f_energy_class)                                              as energy_class,
  min(m.confidence) filter (where m.rule <> 'ANCHOR')                as match_confidence,
  bool_or(m.is_relisted)                                             as relisted,
  (not bool_or(m.is_active) and not bool_or(m.is_sold))              as probably_sold,
  max(m.removed_at) filter (where m.is_sold and not m.sold_before_tracking)
                                                                     as sold_confirmed_at
from m
group by m.property_id;

comment on view v_property is
  'One row per property (flat, house or plot) across sites and re-posts: merged values, price range, status, match confidence.';

-- ---------------------------------------------------------------------------------------------
-- v_interest_properties: the rows of v_property (same columns, same definitions) whose status is
-- ACTIVE and whose merged values match the interest_profile row of their type, by the rules of
-- v_interest_listings (R__20): a null or empty profile value is no limit and an unknown value
-- never excludes a row; price = best_price_czk. Like v_interest_listings, it needs an active
-- listing that a crawl covers or that is actively watched, and whose detail was not NOT_SALE.
-- Plots of another kind (property_subtype ostatni) never make a property "of interest": neither
-- a listing of that kind nor a property that has one (as in v_bargain and the plot page).
-- The body repeats v_property's (a view never selects from another view).
-- ---------------------------------------------------------------------------------------------
create or replace view v_interest_properties as
with r as (
  select
    l.*,
    coalesce(pm.approximate_location, false)                         as approx,
    pm.rule,
    pm.confidence,
    l.status in ('ACTIVE', 'MISSING')                                as is_active,
    l.status in ('ACTIVE', 'MISSING')
      and l.last_detail_status is distinct from 'NOT_SALE'
      and not (l.property_type = 'LAND' and l.property_subtype is not distinct from 'ostatni')
      and (l.partition_key is not null
           or exists (select 1 from watchlist w where w.listing_id = l.id and w.active))
                                                                     as is_eligible,
    (l.property_type = 'LAND' and l.property_subtype is not distinct from 'ostatni')
                                                                     as is_other_kind,
    row_number() over (
      partition by l.property_id
      order by l.status not in ('ACTIVE', 'MISSING'), coalesce(pm.approximate_location, false),
               l.detail_fetched_at is null, l.last_seen_at desc, l.id)
                                                                     as prio
  from listing l
  left join property_match pm on pm.listing_id = l.id
  where l.property_id is not null
    and l.property_type in ('FLAT', 'HOUSE', 'LAND')
    and l.last_detail_status is distinct from 'NOT_SALE'
    and (l.partition_key is not null
         or exists (select 1 from watchlist w where w.listing_id = l.id and w.active))
),
m as (
  select
    r.property_id,
    r.source,
    r.property_type,
    r.price_czk,
    r.price_on_request,
    r.first_seen_at,
    r.last_seen_at,
    r.rule,
    r.confidence,
    r.is_active,
    r.is_eligible,
    r.is_other_kind,
    r.status = 'SOLD_CONFIRMED'                                      as is_sold,
    r.sold_before_tracking,
    r.removed_at,
    r.relisted_at is not null and r.status in ('REMOVED', 'SOLD_CONFIRMED')
                                                                     as is_relisted,
    first_value(r.disposition) over (partition by r.property_id
      order by r.disposition is null, r.prio)                        as f_disposition,
    first_value(r.usable_area_m2) over (partition by r.property_id
      order by r.usable_area_m2 is null, r.prio)                     as f_usable_area_m2,
    first_value(r.land_area_m2) over (partition by r.property_id
      order by r.land_area_m2 is null, r.prio)                       as f_land_area_m2,
    first_value(r.city) over (partition by r.property_id
      order by r.city is null, r.prio)                               as f_city,
    first_value(r.district) over (partition by r.property_id
      order by r.district is null, r.prio)                           as f_district,
    first_value(ST_Y(r.location::geometry)) over (partition by r.property_id
      order by r.location is null, r.approx, r.prio)                 as f_lat,
    first_value(ST_X(r.location::geometry)) over (partition by r.property_id
      order by r.location is null, r.approx, r.prio)                 as f_lon,
    first_value(r.top_floor) over (partition by r.property_id
      order by r.top_floor is null, r.top_floor = 'UNKNOWN', r.prio) as f_top_floor,
    first_value(r.heating) over (partition by r.property_id
      order by r.heating is null, r.prio)                            as f_heating,
    first_value(r.insulation) over (partition by r.property_id
      order by r.insulation is null, r.insulation = 'UNKNOWN', r.prio)
                                                                     as f_insulation,
    first_value(r.reconstructed) over (partition by r.property_id
      order by r.reconstructed is null, r.reconstructed = 'UNKNOWN', r.prio)
                                                                     as f_reconstructed,
    first_value(r.reconstruction_year) over (partition by r.property_id
      order by r.reconstruction_year is null, r.prio)                as f_reconstruction_year,
    first_value(r.energy_class) over (partition by r.property_id
      order by r.energy_class is null, r.prio)                       as f_energy_class
  from r
),
p as (
  select
    m.property_id,
    min(m.property_type)                                             as property_type,
    min(m.f_disposition)                                             as disposition,
    min(m.f_usable_area_m2)                                          as usable_area_m2,
    min(m.f_land_area_m2)                                            as land_area_m2,
    min(m.f_city)                                                    as city,
    min(m.f_district)                                                as district,
    min(m.f_lat)                                                     as lat,
    min(m.f_lon)                                                     as lon,
    count(*)::integer                                                as listing_count,
    (count(*) filter (where m.is_active))::integer                   as active_listing_count,
    array_agg(distinct m.source order by m.source)                   as sources,
    case when bool_or(m.is_active) then min(m.price_czk) filter (where m.is_active)
         else min(m.price_czk) end                                   as best_price_czk,
    case when bool_or(m.is_active) then max(m.price_czk) filter (where m.is_active)
         else max(m.price_czk) end                                   as max_price_czk,
    case when bool_or(m.is_active)
         then min(m.price_czk) filter (where m.is_active) is null
              and coalesce(bool_or(m.price_on_request) filter (where m.is_active), false)
         else min(m.price_czk) is null and bool_or(m.price_on_request) end
                                                                     as price_on_request,
    min(m.first_seen_at)                                             as first_seen_at,
    max(m.last_seen_at)                                              as last_seen_at,
    case when bool_or(m.is_active) then 'ACTIVE'
         when bool_or(m.is_sold) then 'SOLD_CONFIRMED'
         else 'REMOVED' end                                          as status,
    min(m.f_top_floor)                                               as top_floor,
    min(m.f_heating)                                                 as heating,
    min(m.f_insulation)                                              as insulation,
    min(m.f_reconstructed)                                           as reconstructed,
    min(m.f_reconstruction_year)                                     as reconstruction_year,
    min(m.f_energy_class)                                            as energy_class,
    min(m.confidence) filter (where m.rule <> 'ANCHOR')              as match_confidence,
    bool_or(m.is_relisted)                                           as relisted,
    (not bool_or(m.is_active) and not bool_or(m.is_sold))            as probably_sold,
    max(m.removed_at) filter (where m.is_sold and not m.sold_before_tracking)
                                                                     as sold_confirmed_at,
    (bool_or(m.is_eligible) and not bool_or(m.is_other_kind))        as eligible
  from m
  group by m.property_id
)
select
  p.property_id,
  p.property_type,
  p.disposition,
  p.usable_area_m2,
  p.land_area_m2,
  p.city,
  p.district,
  p.lat,
  p.lon,
  p.listing_count,
  p.active_listing_count,
  p.sources,
  p.best_price_czk,
  p.max_price_czk,
  p.price_on_request,
  p.first_seen_at,
  p.last_seen_at,
  p.status,
  p.top_floor,
  p.heating,
  p.insulation,
  p.reconstructed,
  p.reconstruction_year,
  p.energy_class,
  p.match_confidence,
  p.relisted,
  p.probably_sold,
  p.sold_confirmed_at
from p
join interest_profile ip on ip.property_type = p.property_type
where p.status = 'ACTIVE'
  and p.eligible
  and (ip.max_price_czk is null or p.best_price_czk is null or p.best_price_czk <= ip.max_price_czk)
  and (ip.min_price_czk is null or p.best_price_czk is null or p.best_price_czk >= ip.min_price_czk)
  and (ip.min_area_m2 is null or p.usable_area_m2 is null or p.usable_area_m2 >= ip.min_area_m2)
  and (ip.min_land_m2 is null or p.land_area_m2 is null or p.land_area_m2 >= ip.min_land_m2)
  and (coalesce(cardinality(ip.dispositions), 0) = 0 or p.disposition is null
       or p.disposition = any(ip.dispositions))
  and (coalesce(cardinality(ip.districts), 0) = 0 or p.district is null
       or p.district = any(ip.districts))
  and (p.property_type <> 'FLAT' or not ip.top_floor_only or p.top_floor = 'YES'
       or (ip.include_unknown_floor and coalesce(p.top_floor, 'UNKNOWN') = 'UNKNOWN'));

comment on view v_interest_properties is
  'ACTIVE properties whose merged values match interest_profile (INTEREST_*); the columns of v_property.';
