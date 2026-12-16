-- R__70: bargains (phase 3). Repeatable: Flyway reapplies it whenever it changes.
-- Exception to the "tables only" rule of docs/CONTRACTS.md section 5 (documented there in the
-- changelog): this view reads v_property, v_interest_properties and v_property_flags (R__65, which
-- sorts before it), because a property's merged price, area, disposition and place must be exactly
-- what the web UI shows, and R__60 promises that its views are never dropped (create or replace),
-- so a dependent view is safe. R__70 sorts after R__60. No grants and no role names here.
--
-- One row per ACTIVE property with a known price (best_price_czk) and usable area (plots: land
-- area) that is a bargain by at least one rule; thresholds from bargain_profile (BARGAIN_* settings; defaults 15 / 5 / 5).
-- A house (cottage too) priced below house_min_price_czk (BARGAIN_HOUSE_MIN_PRICE_CZK, default
-- 1,000,000) is no bargain and no comparable: such listings are plots, ruins or shares.
-- Comparable class (comparable_class): FLAT; HOUSE_COTTAGE when any listing of the property has a
-- property_subtype with chat / chalup or a title that starts a word with chat / chalup; else
-- HOUSE; LAND for building plots only (a listing with property_subtype 'stavebni', none 'ostatni';
-- plots of unknown or another kind are not evaluated). Properties are compared only within their
-- class. Plots (no district fallback: the median rule needs min_comparables in the same town and
-- size band; the price-drop rule applies as for all): price per m2 is best_price_czk / land_area_m2, compared within a size band (dkey
-- '<1000', '1000-2000', '2000-3500', '>3500' m2 of land), no price floor; usable_area_m2 is null, land_area_m2
-- (the last column) is the plot size.
--   below_median: price per m2 (best_price_czk / usable_area_m2, for houses too) is at least
--     below_median_pct % below the median price per m2 of the comparables: ACTIVE properties of the
--     same comparable class and the same city (flats: the same disposition), the property itself
--     excluded; at least min_comparables of them. With fewer, the same district (and disposition for flats);
--     with fewer again the property is not evaluated. comparable_scope says 'town' or 'district'.
--   price_drop: the current asking price of an active listing is at least price_drop_pct % below
--     the highest price that listing ever asked (listing_price); the listing with the biggest drop
--     counts. drop_since = when the first lower price after the last peak was observed.
-- discount_pct, median_price_per_m2, comparable_count and comparable_scope are filled whenever a
-- comparison exists (also when the discount is below the threshold); peak_price_czk, drop_pct and
-- drop_since whenever the price is below its peak. bargain_score = the larger of the two
-- percentages (the sort key). in_interest: the property is in v_interest_properties.
-- flag_* / renovation / flags / flagged come from v_property_flags (R__65): red flags found in the
-- listing texts; the web UI and the MCP tool hide flagged bargains unless asked.
drop view if exists v_bargain;
create view v_bargain as
with cfg as (
  select
    coalesce((select below_median_pct from bargain_profile), 15)  as median_pct,
    coalesce((select min_comparables from bargain_profile), 5)    as min_comp,
    coalesce((select price_drop_pct from bargain_profile), 5)     as drop_pct,
    coalesce((select house_min_price_czk from bargain_profile), 1000000) as house_min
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
    p.land_area_m2,
    p.best_price_czk / case when p.property_type = 'LAND' then p.land_area_m2
                            else p.usable_area_m2 end               as ppm,
    case when p.property_type = 'FLAT' then 'FLAT'
         when p.property_type = 'LAND' then 'LAND'
         when exists (select 1 from listing l
                      where l.property_id = p.property_id
                        and (l.property_subtype ~* 'chat|chalup' or l.title ~* '\m(chat|chalup)'))
           then 'HOUSE_COTTAGE'
         else 'HOUSE' end                                           as comparable_class,
    case when p.property_type = 'FLAT' then p.disposition
         when p.property_type = 'LAND'
           then case when p.land_area_m2 < 1000 then '<1000'
                     when p.land_area_m2 < 2000 then '1000-2000'
                     when p.land_area_m2 < 3500 then '2000-3500'
                     else '>3500' end
         else 'HOUSE' end                                           as dkey
  from v_property p
  cross join cfg
  where p.status = 'ACTIVE'
    and p.property_type in ('FLAT', 'HOUSE', 'LAND')
    and p.best_price_czk > 0
    and case when p.property_type = 'LAND' then p.land_area_m2 > 0 else p.usable_area_m2 > 0 end
    and (p.property_type <> 'HOUSE' or p.best_price_czk >= cfg.house_min)
    and (p.property_type <> 'LAND'
         or (exists (select 1 from listing l
                     where l.property_id = p.property_id and l.property_subtype = 'stavebni')
             and not exists (select 1 from listing l
                             where l.property_id = p.property_id and l.property_subtype = 'ostatni')))
),
-- Per property: the sorted price-per-m2 values of everything it is compared with, in its town and
-- in its district, itself included (windows, no self-join: the planner cannot estimate a CTE and
-- a quadratic join was minutes slow). A property without a city, district or (flats) disposition
-- is alone in its partition: no comparables.
w as materialized (
  select
    b.*,
    count(*) over wt                                                as t_n,
    array_agg(b.ppm) over wts                                       as t_arr,
    count(*) over wd                                                as d_n,
    array_agg(b.ppm) over wds                                       as d_arr
  from base b
  window
    wt  as (partition by b.comparable_class, coalesce(b.city, b.property_id::text),
                         coalesce(b.dkey, b.property_id::text)),
    wts as (wt order by b.ppm rows between unbounded preceding and unbounded following),
    wd  as (partition by b.comparable_class, coalesce(b.district, b.property_id::text),
                         coalesce(b.dkey, b.property_id::text)),
    wds as (wd order by b.ppm rows between unbounded preceding and unbounded following)
),
-- Scope: the town when it has at least min_comp comparables (itself excluded), else the district
-- (never for plots: a village plot is not compared with a district median that includes towns).
s as (
  select
    w.*,
    case when w.t_n - 1 >= cfg.min_comp then 'town'
         when w.d_n - 1 >= cfg.min_comp and w.comparable_class <> 'LAND' then 'district'
    end                                                             as scope
  from w
  cross join cfg
),
-- n = comparables plus the property itself; k = its position in the sorted array. The median of
-- the others is the middle element(s) of the array without position k.
c as (
  select
    s.property_id,
    s.scope,
    case s.scope when 'town' then s.t_n else s.d_n end              as n,
    case s.scope when 'town' then array_position(s.t_arr, s.ppm)
                 else array_position(s.d_arr, s.ppm) end            as k,
    case s.scope when 'town' then s.t_arr else s.d_arr end          as arr
  from s
  where s.scope is not null
),
cmp as materialized (
  select
    c.property_id,
    c.scope,
    c.n - 1                                                         as n,
    case when c.n % 2 = 0
         then c.arr[c.n / 2 + case when c.n / 2 >= c.k then 1 else 0 end]
         else (c.arr[(c.n - 1) / 2 + case when (c.n - 1) / 2 >= c.k then 1 else 0 end]
             + c.arr[(c.n - 1) / 2 + 1 + case when (c.n - 1) / 2 + 1 >= c.k then 1 else 0 end])
              / 2 end                                               as med
  from c
),
drops as materialized (
  select distinct on (l.property_id)
    l.property_id,
    o.peak                                                          as peak_price_czk,
    l.price_czk                                                     as current_price_czk,
    o.since                                                         as drop_since
  from listing l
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
  where l.property_id is not null
    and l.status in ('ACTIVE', 'MISSING')
    and l.price_czk > 0
    and o.peak > l.price_czk
  order by l.property_id, (o.peak - l.price_czk)::numeric / o.peak desc, l.id
),
interest as materialized (
  select property_id from v_interest_properties
),
r as (
  select
    b.property_id,
    b.property_type,
    b.comparable_class,
    b.disposition,
    b.usable_area_m2,
    b.land_area_m2,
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
  left join cmp c on c.property_id = b.property_id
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
  (i.property_id is not null)                                       as in_interest,
  r.comparable_class,
  coalesce(f.flag_share, false)                                     as flag_share,
  coalesce(f.flag_demolition, false)                                as flag_demolition,
  coalesce(f.flag_auction, false)                                   as flag_auction,
  coalesce(f.flag_lifelong_tenancy, false)                          as flag_lifelong_tenancy,
  coalesce(f.flag_easement, false)                                  as flag_easement,
  coalesce(f.flag_rental, false)                                    as flag_rental,
  f.renovation,
  coalesce(f.flags, '{}'::text[])                                   as flags,
  coalesce(f.flagged, false)                                        as flagged,
  r.land_area_m2
from r
left join interest i on i.property_id = r.property_id
left join v_property_flags f on f.property_id = r.property_id
where r.below_median or r.price_drop;

comment on view v_bargain is
  'ACTIVE properties priced well below comparables (median price per m2) or cut by a few % from their peak price; thresholds in bargain_profile.';
