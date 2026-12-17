-- TEST ONLY (P2-C). Never a main migration.
-- Stand-ins for the objects P2-A creates, with exactly the frozen columns of docs/PHASE2.md:
--   * listing.property_id
--   * v_property and v_interest_properties (one row per property)
--   * property_id and relisted appended to v_removed_listings
-- Applied after Flyway, only in the web UI tests' own database (WebUiTestDatabase), so no other
-- test sees it. Idempotent. Once P2-A is merged the real objects exist too; this script then
-- replaces the views in that test database only (and drops a foreign key from listing.property_id),
-- so the web tests keep their seeded data. The integrator checks the pages against the real views.

alter table listing add column if not exists property_id bigint;

do $$
declare c record;
begin
  for c in
    select con.conname
    from pg_constraint con
    join pg_attribute a on a.attrelid = con.conrelid and a.attnum = any (con.conkey)
    where con.conrelid = 'listing'::regclass and con.contype = 'f' and a.attname = 'property_id'
  loop
    execute format('alter table listing drop constraint %I', c.conname);
  end loop;
end $$;

drop view if exists v_interest_properties;
drop view if exists v_property;
drop table if exists stub_property;

create table stub_property (
  property_id          bigint primary key,
  property_type        text    not null,
  disposition          text,
  usable_area_m2       numeric,
  land_area_m2         numeric,
  city                 text,
  district             text,
  lat                  double precision,
  lon                  double precision,
  listing_count        integer,
  active_listing_count integer,
  sources              text[],
  best_price_czk       bigint,
  max_price_czk        bigint,
  price_on_request     boolean not null default false,
  first_seen_at        timestamptz,
  last_seen_at         timestamptz,
  status               text    not null default 'ACTIVE',
  top_floor            text,
  heating              text[],
  insulation           text,
  reconstructed        text,
  reconstruction_year  integer,
  energy_class         text,
  match_confidence     numeric,
  relisted             boolean not null default false,
  -- stub only: the row is also in v_interest_properties
  in_interest          boolean not null default true
);

create view v_property as
select property_id, property_type, disposition, usable_area_m2, land_area_m2, city, district,
       lat, lon, listing_count, active_listing_count, sources, best_price_czk, max_price_czk,
       price_on_request, first_seen_at, last_seen_at, status, top_floor, heating, insulation,
       reconstructed, reconstruction_year, energy_class, match_confidence, relisted
from stub_property;

create view v_interest_properties as
select property_id, property_type, disposition, usable_area_m2, land_area_m2, city, district,
       lat, lon, listing_count, active_listing_count, sources, best_price_czk, max_price_czk,
       price_on_request, first_seen_at, last_seen_at, status, top_floor, heating, insulation,
       reconstructed, reconstruction_year, energy_class, match_confidence, relisted
from stub_property
where in_interest;

-- v_removed_listings: its 36 frozen columns (CONTRACTS.md 5.4) from the real view, then
-- property_id and relisted. stub_relisted names the removals that count as relisted.
create table if not exists stub_relisted (listing_id bigint primary key);

do $$
begin
  if to_regclass('stub_removed_listings_base') is null then
    alter view v_removed_listings rename to stub_removed_listings_base;
  end if;
end $$;

drop view if exists v_removed_listings;

create view v_removed_listings as
select b.listing_id, b.source, b.external_id, b.url, b.title, b.property_type,
       b.property_subtype, b.disposition, b.usable_area_m2, b.land_area_m2, b.locality_text,
       b.city, b.district, b.region, b.lat, b.lon, b.status, b.removed_at, b.removal_evidence,
       b.last_detail_status, b.first_seen_at, b.last_seen_at, b.missing_since, b.relist_count,
       b.reserved, b.seller_kind, b.agency_name, b.first_price_czk, b.last_price_czk,
       b.last_price_observed_at, b.discount_czk, b.discount_pct, b.price_per_m2,
       b.days_on_market, b.price_points, b.sold_before_tracking,
       l.property_id,
       (r.listing_id is not null) as relisted
from stub_removed_listings_base b
join listing l on l.id = b.listing_id
left join stub_relisted r on r.listing_id = b.listing_id;
