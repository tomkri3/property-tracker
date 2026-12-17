-- R__10: core views (package 0B). Repeatable: Flyway reapplies it whenever it changes.
-- Rules (docs/CONTRACTS.md section 5): a view selects only from tables, never from another view;
-- drop + create so the file can change; no grants and no role names here.

-- ---------------------------------------------------------------------------------------------
-- v_removed_listings: listings that left the market (REMOVED or SOLD_CONFIRMED) with their first
-- and last asking price. "Last price" is the last numeric price we observed (the "removed at last
-- asking price" figure), not a transaction price.
--   discount_czk / discount_pct: first minus last; positive = the price was reduced.
--   price_per_m2: last price / usable area.
--   days_on_market: Europe/Prague dates, first seen to removed, never negative.
--   sold_before_tracking (FIX-B, V4, last column): the first sighting already said sold. Such a
--     listing keeps its row, but removed_at and days_on_market are null: the day we first saw it
--     is no removal date, and it had no time on the market while tracked.
--   property_id, relisted (P2-A, V7, appended): the listing's property, and whether a later
--     listing of the same property relisted this removal (listing.relisted_at). A relisted removal
--     is a re-post or a move to another site, not a sale: "probably sold" statistics leave it out.
-- ---------------------------------------------------------------------------------------------
drop view if exists v_removed_listings;
create view v_removed_listings as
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
  l.region,
  ST_Y(l.location::geometry)             as lat,
  ST_X(l.location::geometry)             as lon,
  l.status,
  case when not l.sold_before_tracking then l.removed_at end
                                         as removed_at,
  l.removal_evidence,
  l.last_detail_status,
  l.first_seen_at,
  l.last_seen_at,
  l.missing_since,
  l.relist_count,
  l.reserved,
  l.seller_kind,
  l.agency_name,
  fp.price_czk                           as first_price_czk,
  lp.price_czk                           as last_price_czk,
  lp.observed_at                         as last_price_observed_at,
  fp.price_czk - lp.price_czk            as discount_czk,
  case when fp.price_czk > 0 and lp.price_czk is not null
       then round(100.0 * (fp.price_czk - lp.price_czk) / fp.price_czk, 1)
  end                                    as discount_pct,
  case when lp.price_czk is not null and l.usable_area_m2 > 0
       then round(lp.price_czk / l.usable_area_m2)
  end                                    as price_per_m2,
  case when not l.sold_before_tracking
       then greatest(0, (l.removed_at at time zone 'Europe/Prague')::date
                        - (l.first_seen_at at time zone 'Europe/Prague')::date)
  end                                    as days_on_market,
  (select count(*) from listing_price c where c.listing_id = l.id)::integer
                                         as price_points,
  l.sold_before_tracking,
  l.property_id,
  (l.relisted_at is not null and l.status in ('REMOVED', 'SOLD_CONFIRMED'))
                                         as relisted
from listing l
left join lateral (
  select p.price_czk
  from listing_price p
  where p.listing_id = l.id and p.price_czk is not null
  order by p.observed_at asc
  limit 1
) fp on true
left join lateral (
  select p.price_czk, p.observed_at
  from listing_price p
  where p.listing_id = l.id and p.price_czk is not null
  order by p.observed_at desc
  limit 1
) lp on true
where l.status in ('REMOVED', 'SOLD_CONFIRMED');

comment on view v_removed_listings is
  'Removed or sold listings with first and last asking price, discount, price per m2 and days on market.';

-- ---------------------------------------------------------------------------------------------
-- v_crawl_health: one row per source, partition and run kind (DETAIL and WATCHLIST rows have a
-- null partition): the last run (status, seen vs site_total, errors), the last COMPLETE run and
-- counts over the last 24 hours.
-- ---------------------------------------------------------------------------------------------
drop view if exists v_crawl_health;
create view v_crawl_health as
with last_run as (
  select distinct on (r.source, coalesce(r.partition, ''), r.kind) r.*
  from crawl_run r
  order by r.source, coalesce(r.partition, ''), r.kind, r.started_at desc, r.id desc
),
last_complete as (
  select distinct on (r.source, coalesce(r.partition, ''), r.kind)
         r.source, r.partition, r.kind, r.id, r.finished_at, r.site_total, r.seen, r.items_scanned
  from crawl_run r
  where r.status = 'COMPLETE'
  order by r.source, coalesce(r.partition, ''), r.kind, r.started_at desc, r.id desc
),
stats as (
  select
    r.source,
    coalesce(r.partition, '') as partition_key,
    r.kind,
    count(*)::integer as runs_total,
    (count(*) filter (where r.started_at > now() - interval '24 hours'))::integer as runs_24h,
    (count(*) filter (where r.status = 'COMPLETE' and r.started_at > now() - interval '24 hours'))::integer
      as complete_24h,
    (count(*) filter (where r.status = 'PARTIAL' and r.started_at > now() - interval '24 hours'))::integer
      as partial_24h,
    (count(*) filter (where r.status = 'FAILED' and r.started_at > now() - interval '24 hours'))::integer
      as failed_24h,
    coalesce(sum(r.errors) filter (where r.started_at > now() - interval '24 hours'), 0)::integer
      as errors_24h,
    coalesce(sum(r.parse_errors) filter (where r.started_at > now() - interval '24 hours'), 0)::integer
      as parse_errors_24h,
    coalesce(sum(r.requests) filter (where r.started_at > now() - interval '24 hours'), 0)::integer
      as requests_24h
  from crawl_run r
  group by r.source, coalesce(r.partition, ''), r.kind
)
select
  lr.source,
  lr.partition,
  lr.kind,
  lr.id                    as last_run_id,
  lr.mode                  as last_mode,
  lr.status                as last_status,
  lr.started_at            as last_started_at,
  lr.finished_at           as last_finished_at,
  lr.site_total            as last_site_total,
  lr.items_scanned         as last_items_scanned,
  lr.seen                  as last_seen,
  case when lr.site_total > 0
       then round(100.0 * lr.items_scanned / lr.site_total, 1)
  end                      as last_coverage_pct,
  lr.new                   as last_new,
  lr.changed               as last_changed,
  lr.pages                 as last_pages,
  lr.requests              as last_requests,
  lr.errors                as last_errors,
  lr.parse_errors          as last_parse_errors,
  lr.incomplete_reason     as last_incomplete_reason,
  lr.error_message         as last_error_message,
  lc.id                    as last_complete_run_id,
  lc.finished_at           as last_complete_at,
  round((extract(epoch from (now() - lc.finished_at)) / 3600.0)::numeric, 1)
                           as hours_since_complete,
  lc.site_total            as last_complete_site_total,
  lc.seen                  as last_complete_seen,
  s.runs_total,
  s.runs_24h,
  s.complete_24h,
  s.partial_24h,
  s.failed_24h,
  s.errors_24h,
  s.parse_errors_24h,
  s.requests_24h
from last_run lr
join stats s
  on s.source = lr.source and s.partition_key = coalesce(lr.partition, '') and s.kind = lr.kind
left join last_complete lc
  on lc.source = lr.source and coalesce(lc.partition, '') = coalesce(lr.partition, '')
     and lc.kind = lr.kind;

comment on view v_crawl_health is
  'Per source, partition and run kind: last run, last COMPLETE run, seen vs site_total and 24 h counts.';
