-- V9 (phase 3): the "New" inbox and bargain detection.
--
-- listing_seen: the inbox state, one row per listing the owner has seen (clicked "Seen", "Mark all
-- seen", or opened through /go/{listingId}). It is keyed by LISTING, not by property, on purpose:
-- property ids are rebuilt by the full matching run (a group keeps the id of its first listing
-- that has one, but a merge or split can drop an id), whereas a listing id never changes. A
-- property is "new" while at least one of its listings has no row here, so a seen property that
-- later gets another listing (a new portal, a re-post) resurfaces by itself, whatever its id is.
-- A price change touches no row: only a new listing resurfaces a property.
--
-- Baseline: every listing that exists when this migration runs counts as seen, so the inbox starts
-- empty and fills with listings first seen after the deploy.
--
-- bargain_profile: the thresholds of v_bargain (R__70). One row; the application overwrites it from
-- BARGAIN_BELOW_MEDIAN_PCT, BARGAIN_MIN_COMPARABLES and BARGAIN_PRICE_DROP_PCT on every startup.

create table listing_seen (
  listing_id bigint      primary key references listing (id) on delete cascade,
  seen_at    timestamptz not null default now()
);

comment on table listing_seen is
  'Listings the owner has seen (New inbox). A property is new while a listing of it has no row.';

insert into listing_seen (listing_id, seen_at)
select id, now() from listing;

create table bargain_profile (
  id                boolean      primary key default true,
  below_median_pct  numeric(5, 2) not null default 15,
  min_comparables   integer      not null default 5,
  price_drop_pct    numeric(5, 2) not null default 5,
  constraint bargain_profile_single_ck check (id),
  constraint bargain_profile_values_ck
    check (below_median_pct > 0 and below_median_pct < 100
           and min_comparables >= 1
           and price_drop_pct > 0 and price_drop_pct < 100)
);

comment on table bargain_profile is
  'Thresholds of v_bargain: price per m2 this many % below the median, at least this many comparables, a price cut of at least this many %.';

insert into bargain_profile default values;
