-- R__70: bargains (phase 3). Repeatable: Flyway reapplies it whenever it changes.
-- Exception to the "tables only" rule of docs/CONTRACTS.md section 5 (documented there in the
-- changelog): this view reads v_property and v_interest_properties, because a property's merged
-- price, area, disposition and place must be exactly what the web UI shows, and R__60 promises that
-- its views are never dropped (create or replace), so a dependent view is safe. R__70 sorts after
-- R__60. No grants and no role names here.
--
-- One row per ACTIVE property with a known price (best_price_czk) and usable area that is a bargain
-- by at least one rule; thresholds from bargain_profile (BARGAIN_* settings; defaults 15 / 5 / 5):
--   below_median: price per m2 (best_price_czk / usable_area_m2, for houses too) is at least
--     below_median_pct % below the median price per m2 of the comparables: ACTIVE properties of the
--     same type and the same city (flats: the same disposition), the property itself excluded; at
--     least min_comparables of them. With fewer, the same district (and disposition for flats);
--     with fewer again the property is not evaluated. comparable_scope says 'town' or 'district'.
--   price_drop: the current asking price of an active listing is at least price_drop_pct % below
--     the highest price that listing ever asked (listing_price); the listing with the biggest drop
--     counts. drop_since = when the first lower price after the last peak was observed.
-- discount_pct, median_price_per_m2, comparable_count and comparable_scope are filled whenever a
-- comparison exists (also when the discount is below the threshold); peak_price_czk, drop_pct and
-- drop_since whenever the price is below its peak. bargain_score = the larger of the two
-- percentages (the sort key). in_interest: the property is in v_interest_properties.
drop view if exists v_bargain;
create view v_bargain as
with cfg as (
  select
    coalesce((select below_median_pct from bargain_profile), 15)  as median_pct,
    coalesce((select min_comparables from bargain_profile), 5)    as min_comp,
    coalesce((select price_drop_pct from bargain_profile), 5)     as drop_pct
),
base as materialized (
  select
    p.property_id,
    p.property_type,
    p.disposition,
    p.usable_area_m2,
    p.city,
    p.district,
    p.best_price_czk,
    p.best_price_czk / p.usable_area_m2                             as ppm,
    case when p.property_type = 'FLAT' then p.disposition else 'HOUSE' end as dkey
  from v_property p
  where p.status = 'ACTIVE'
    and p.property_type in ('FLAT', 'HOUSE')
    and p.best_price_czk > 0
    and p.usable_area_m2 > 0
),
town as (
  select
    b.property_id,
    count(*)                                                        as n,
    (percentile_cont(0.5) within group (order by c.ppm))::numeric as med
  from base b
  join base c
    on c.property_type = b.property_type and c.city = b.city and c.dkey = b.dkey
   and c.property_id <> b.property_id
  group by b.property_id
),
district as (
  select
    b.property_id,
    count(*)                                                        as n,
    (percentile_cont(0.5) within group (order by c.ppm))::numeric as med
  from base b
  join base c
    on c.property_type = b.property_type and c.district = b.district and c.dkey = b.dkey
   and c.property_id <> b.property_id
  where not exists (
    select 1 from town t, cfg where t.property_id = b.property_id and t.n >= cfg.min_comp)
  group by b.property_id
),
cmp as (
  select
    b.property_id,
    case when t.n >= cfg.min_comp then 'town'
         when d.n >= cfg.min_comp then 'district' end               as scope,
    case when t.n >= cfg.min_comp then t.n
         when d.n >= cfg.min_comp then d.n end                      as n,
    case when t.n >= cfg.min_comp then t.med
         when d.n >= cfg.min_comp then d.med end                    as med
  from base b
  cross join cfg
  left join town t on t.property_id = b.property_id
  left join district d on d.property_id = b.property_id
),
drops as (
  select distinct on (l.property_id)
    l.property_id,
    o.peak                                                          as peak_price_czk,
    l.price_czk                                                     as current_price_czk,
    o.since                                                         as drop_since
  from listing l
  join base b on b.property_id = l.property_id
  join lateral (
    select
      m.peak,
      (select min(h.observed_at) from listing_price h
        where h.listing_id = l.id and h.price_czk < m.peak
          and h.observed_at > (select max(h2.observed_at) from listing_price h2
                               where h2.listing_id = l.id and h2.price_czk = m.peak)) as since
    from (select max(h.price_czk) as peak from listing_price h
          where h.listing_id = l.id and h.price_czk is not null) m
  ) o on true
  where l.status in ('ACTIVE', 'MISSING')
    and l.price_czk > 0
    and o.peak > l.price_czk
  order by l.property_id, (o.peak - l.price_czk)::numeric / o.peak desc, l.id
),
r as (
  select
    b.property_id,
    b.property_type,
    b.disposition,
    b.usable_area_m2,
    b.city,
    b.district,
    b.best_price_czk                                                as price_czk,
    round(b.ppm)                                                    as price_per_m2,
    round(c.med)                                                    as median_price_per_m2,
    case when c.scope is not null then round(100.0 * (1 - b.ppm / c.med), 1) end
                                                                    as discount_pct,
    c.n::integer                                                    as comparable_count,
    c.scope                                                         as comparable_scope,
    (c.scope is not null and b.ppm * 100 <= c.med * (100 - cfg.median_pct))
                                                                    as below_median,
    d.peak_price_czk,
    case when d.property_id is not null
         then round(100.0 * (d.peak_price_czk - d.current_price_czk) / d.peak_price_czk, 1) end
                                                                    as drop_pct,
    d.drop_since,
    (d.property_id is not null
     and (d.peak_price_czk - d.current_price_czk) * 100 >= d.peak_price_czk * cfg.drop_pct)
                                                                    as price_drop
  from base b
  cross join cfg
  join cmp c on c.property_id = b.property_id
  left join drops d on d.property_id = b.property_id
)
select
  r.property_id,
  r.property_type,
  r.disposition,
  r.usable_area_m2,
  r.city,
  r.district,
  r.price_czk,
  r.price_per_m2,
  r.median_price_per_m2,
  r.discount_pct,
  r.comparable_count,
  r.comparable_scope,
  r.below_median,
  r.peak_price_czk,
  r.drop_pct,
  r.drop_since,
  r.price_drop,
  case when r.below_median and r.price_drop then 'both'
       when r.below_median then 'below_median'
       else 'price_drop' end                                        as bargain_kind,
  greatest(case when r.below_median then r.discount_pct end,
           case when r.price_drop then r.drop_pct end)              as bargain_score,
  exists (select 1 from v_interest_properties i where i.property_id = r.property_id)
                                                                    as in_interest
from r
where r.below_median or r.price_drop;

comment on view v_bargain is
  'ACTIVE properties priced well below comparables (median price per m2) or cut by a few % from their peak price; thresholds in bargain_profile.';
