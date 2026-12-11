-- R__50: reporting views for the Metabase dashboards (package MB). Repeatable: Flyway reapplies it
-- whenever it changes. metabase/provision.py builds its cards on these views.
-- Rules (docs/CONTRACTS.md section 5): a view selects only from tables, never from another view;
-- drop + create so the file can change; no grants and no role names here.

-- ---------------------------------------------------------------------------------------------
-- v_rpt_listings: every listing, whatever its status, with the derived columns the dashboards
-- filter and sort on.
--   price_per_m2: current price / usable area (rounded), null if either is missing.
--   first_price_czk: earliest numeric listing_price; latest_price_czk: price of the latest
--     listing_price row (null when that row is "price on request"). A price drop is
--     latest_price_czk < first_price_czk.
--   floor_text: "floor_np/floors_total" with ? for a missing part; null when both are missing.
--   days_on_market: Europe/Prague dates from first seen by the tracker to removal (or today),
--     never negative.
--   days_listed: the same, but from the portal's own listing date when known.
--   removed_at, days_on_market, days_listed: null for a listing sold before tracking (FIX-B, V4):
--     its first sighting already said sold, so it has no removal date or time on the market of
--     its own; sold_before_tracking (last column) flags it.
--   search_text: title, locality, city and district, lower case without Czech diacritics.
--   heating … energy_class: the building features (FEAT, V3), at the end so existing cards keep
--     their columns.
--   property_id, relisted (P2-A, V7, appended after sold_before_tracking): the listing's property,
--     and whether a later listing of the same property relisted this REMOVED / SOLD_CONFIRMED
--     listing (listing.relisted_at): a re-post. Information only: whether a removal is probably
--     sold depends on whether another listing of the property is still online (review R1 #4).
-- ---------------------------------------------------------------------------------------------
drop view if exists v_rpt_listings;
create view v_rpt_listings as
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
  l.floor_np,
  l.floors_total,
  case when l.floor_np is not null or l.floors_total is not null
       then coalesce(l.floor_np::text, '?') || '/' || coalesce(l.floors_total::text, '?')
  end                                    as floor_text,
  l.top_floor,
  l.locality_text,
  l.city,
  l.district,
  l.region,
  ST_Y(l.location::geometry)             as lat,
  ST_X(l.location::geometry)             as lon,
  l.price_czk,
  l.price_on_request,
  l.price_note,
  case when l.price_czk is not null and l.usable_area_m2 > 0
       then round(l.price_czk / l.usable_area_m2)
  end                                    as price_per_m2,
  fp.price_czk                           as first_price_czk,
  fp.observed_at                         as first_price_observed_at,
  lp.price_czk                           as latest_price_czk,
  lp.observed_at                         as latest_price_observed_at,
  coalesce(pc.price_points, 0)           as price_points,
  l.status,
  l.reserved,
  l.seller_kind,
  l.agency_name,
  l.first_seen_at,
  l.last_seen_at,
  l.source_created_at,
  l.missing_since,
  case when not l.sold_before_tracking then l.removed_at end
                                         as removed_at,
  l.removal_evidence,
  l.detail_fetched_at,
  l.last_detail_status,
  case when not l.sold_before_tracking
       then greatest(0, (coalesce(l.removed_at, now()) at time zone 'Europe/Prague')::date
                        - (l.first_seen_at at time zone 'Europe/Prague')::date)
  end                                    as days_on_market,
  case when not l.sold_before_tracking
       then greatest(0, (coalesce(l.removed_at, now()) at time zone 'Europe/Prague')::date
                        - (coalesce(l.source_created_at, l.first_seen_at)
                           at time zone 'Europe/Prague')::date)
  end                                    as days_listed,
  lower(translate(
    concat_ws(' ', l.title, l.locality_text, l.city, l.district),
    'ÁÄČĎÉĚËÍĹĽŇÓÖÔŔŘŠŤÚŮÜÝŽáäčďéěëíĺľňóöôŕřšťúůüýž',
    'AACDEEEILLNOOORRSTUUUYZaacdeeeillnooorrstuuuyz'))
                                         as search_text,
  l.heating,
  l.heating_raw,
  l.insulation,
  l.reconstructed,
  l.reconstruction_year,
  l.building_condition,
  l.energy_class,
  l.sold_before_tracking,
  l.property_id,
  (l.relisted_at is not null and l.status in ('REMOVED', 'SOLD_CONFIRMED'))
                                         as relisted
from listing l
left join lateral (
  select p.price_czk, p.observed_at
  from listing_price p
  where p.listing_id = l.id and p.price_czk is not null
  order by p.observed_at asc
  limit 1
) fp on true
left join lateral (
  select p.price_czk, p.observed_at
  from listing_price p
  where p.listing_id = l.id
  order by p.observed_at desc
  limit 1
) lp on true
left join lateral (
  select count(*)::integer as price_points
  from listing_price p
  where p.listing_id = l.id
) pc on true;

comment on view v_rpt_listings is
  'Reporting: every listing with price per m2, first and latest price, floor text, days listed and a search column.';

-- ---------------------------------------------------------------------------------------------
-- v_rpt_listing_points: listings that have a location, as lat/lon for Metabase pin maps.
--   removed_at: null for a listing sold before tracking (FIX-B), flagged in the last column.
-- ---------------------------------------------------------------------------------------------
drop view if exists v_rpt_listing_points;
create view v_rpt_listing_points as
select
  l.id                                   as listing_id,
  l.source,
  l.url,
  l.title,
  l.property_type,
  l.disposition,
  l.usable_area_m2,
  l.land_area_m2,
  l.locality_text,
  l.city,
  l.district,
  l.price_czk,
  l.price_on_request,
  case when l.price_czk is not null and l.usable_area_m2 > 0
       then round(l.price_czk / l.usable_area_m2)
  end                                    as price_per_m2,
  l.status,
  l.first_seen_at,
  case when not l.sold_before_tracking then l.removed_at end
                                         as removed_at,
  ST_Y(l.location::geometry)             as lat,
  ST_X(l.location::geometry)             as lon,
  l.sold_before_tracking
from listing l
where l.location is not null;

comment on view v_rpt_listing_points is
  'Reporting: listings with a location, with lat/lon for pin maps.';

-- ---------------------------------------------------------------------------------------------
-- v_rpt_property_pairs (P2-MB): one row per unordered pair of listings of the same property
-- (listing.property_id, P2-A), side by side, for the "Cross-site duplicates" dashboard. A
-- property with n listings gives n(n-1)/2 pairs (a triple gives 3).
--   Orientation: listing a is the one whose (source, id) sorts first, so site_pair reads
--     "bazos + idnes", "idnes + remax" and so on; same_source marks a pair on one site (only a
--     relist can give one, CONTRACTS.md section 5.6).
--   rule, confidence, evidence: the property_match row that links the two directly, i.e. the
--     row of one of them whose evidence.matched_listing_id is the other; null when both joined
--     the property through a third listing (direct = false).
--   distance_m: evidence.distance_m (the rules with a location); price_diff_pct: the price
--     difference in % of the lower price; area_diff_m2: the usable-area difference.
-- ---------------------------------------------------------------------------------------------
drop view if exists v_rpt_property_pairs;
create view v_rpt_property_pairs as
select
  a.property_id,
  a.property_type,
  a.source || ' + ' || b.source          as site_pair,
  a.source = b.source                    as same_source,
  a.source                               as source_a,
  b.source                               as source_b,
  a.id                                   as listing_id_a,
  b.id                                   as listing_id_b,
  a.url                                  as url_a,
  b.url                                  as url_b,
  a.title                                as title_a,
  b.title                                as title_b,
  a.status                               as status_a,
  b.status                               as status_b,
  a.price_czk                            as price_czk_a,
  b.price_czk                            as price_czk_b,
  a.usable_area_m2                       as usable_area_m2_a,
  b.usable_area_m2                       as usable_area_m2_b,
  a.land_area_m2                         as land_area_m2_a,
  b.land_area_m2                         as land_area_m2_b,
  a.disposition                          as disposition_a,
  b.disposition                          as disposition_b,
  a.city                                 as city_a,
  b.city                                 as city_b,
  a.first_seen_at                        as first_seen_at_a,
  b.first_seen_at                        as first_seen_at_b,
  k.listing_id is not null               as direct,
  k.rule,
  k.confidence,
  k.evidence,
  (k.evidence ->> 'distance_m')::numeric as distance_m,
  case when a.price_czk > 0 and b.price_czk > 0
       then round(100.0 * abs(a.price_czk - b.price_czk) / least(a.price_czk, b.price_czk), 1)
  end                                    as price_diff_pct,
  abs(a.usable_area_m2 - b.usable_area_m2)
                                         as area_diff_m2
from listing a
join listing b
  on b.property_id = a.property_id
 and (a.source, a.id) < (b.source, b.id)
left join lateral (
  select pm.listing_id, pm.rule, pm.confidence, pm.evidence
  from property_match pm
  where pm.rule <> 'ANCHOR'
    and ((pm.listing_id = b.id and pm.evidence ->> 'matched_listing_id' = a.id::text)
      or (pm.listing_id = a.id and pm.evidence ->> 'matched_listing_id' = b.id::text))
  order by pm.listing_id
  limit 1
) k on true
where a.property_id is not null;

comment on view v_rpt_property_pairs is
  'Reporting: every pair of listings of the same property, side by side, with the rule, confidence and evidence that link them directly.';

-- ---------------------------------------------------------------------------------------------
-- v_rpt_relists (P2-MB): one row per relisted removal: a REMOVED / SOLD_CONFIRMED listing r
-- that a later listing n of the same property followed within the relist window (P2-A,
-- listing.relisted_at / relisted_as_listing_id; CONTRACTS.md section 5.6): a re-post. Being
-- relisted is information only; the removal is probably sold only once no listing of the property
-- is online any more (review R1 #4).
--   removed_at: r's removal (null for a listing sold before tracking, as in v_removed_listings;
--     a relist clears that flag, so it is normally set).
--   price_at_removal_czk: r's last numeric listing_price ("removed at last asking price").
--   relisted_at: n's appearance (the earlier of its first_seen_at and source_created_at).
--   relist_first_price_czk: n's first numeric listing_price; relist_price_czk: its current one.
--   days_to_relist: Europe/Prague dates from removal to relist; up to the relist grace (3 days)
--     below zero when n appeared just before r was marked removed.
--   price_change_pct: relist first price vs price at removal, in % (negative = cheaper).
-- ---------------------------------------------------------------------------------------------
drop view if exists v_rpt_relists;
create view v_rpt_relists as
select
  r.property_id,
  r.property_type,
  r.id                                   as removed_listing_id,
  r.source                               as removed_source,
  r.url                                  as removed_url,
  r.title                                as removed_title,
  r.status                               as removed_status,
  r.removal_evidence,
  r.first_seen_at                        as removed_first_seen_at,
  case when not r.sold_before_tracking then r.removed_at end
                                         as removed_at,
  rp.price_czk                           as price_at_removal_czk,
  n.id                                   as relist_listing_id,
  n.source                               as relist_source,
  n.url                                  as relist_url,
  n.status                               as relist_status,
  r.relisted_at,
  np.price_czk                           as relist_first_price_czk,
  n.price_czk                            as relist_price_czk,
  case when not r.sold_before_tracking
       then (r.relisted_at at time zone 'Europe/Prague')::date
            - (r.removed_at at time zone 'Europe/Prague')::date
  end                                    as days_to_relist,
  case when rp.price_czk > 0 and np.price_czk is not null
       then round(100.0 * (np.price_czk - rp.price_czk) / rp.price_czk, 1)
  end                                    as price_change_pct
from listing r
left join listing n on n.id = r.relisted_as_listing_id
left join lateral (
  select p.price_czk
  from listing_price p
  where p.listing_id = r.id and p.price_czk is not null
  order by p.observed_at desc
  limit 1
) rp on true
left join lateral (
  select p.price_czk
  from listing_price p
  where p.listing_id = n.id and p.price_czk is not null
  order by p.observed_at asc
  limit 1
) np on true
where r.relisted_at is not null
  and r.status in ('REMOVED', 'SOLD_CONFIRMED');

comment on view v_rpt_relists is
  'Reporting: removals that a later listing of the same property relisted (a re-post), with both prices and the days in between.';
