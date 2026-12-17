-- V1: initial schema (package 0A). FROZEN: never edit this file once committed.
-- Schema changes are V2+ migrations, written only by the INT and FIX packages.
-- Views live only in repeatable migrations R__NN_<name>.sql (owners: docs/CONTRACTS.md),
-- and views select only from tables.
-- Conventions: timestamps are timestamptz (UTC instants); "Europe/Prague dates" are derived in
-- queries with (ts at time zone 'Europe/Prague')::date. Enum-like columns are upper-case text with
-- CHECK constraints that mirror the Java enums in cz.propertytracker.source.

create extension if not exists postgis;

-- ---------------------------------------------------------------------------------------------
-- crawl_run: one row per run of one source. Crawl runs (kind FULL / NEWEST / RECONCILE) are per
-- partition; DETAIL (detail queue) and WATCHLIST (refresher) runs may have a null partition.
-- ---------------------------------------------------------------------------------------------
create table crawl_run (
  id                bigserial   primary key,
  source            text        not null,
  partition         text,
  kind              text        not null,
  mode              text,
  started_at        timestamptz not null,
  finished_at       timestamptz,
  status            text        not null default 'RUNNING',
  site_total        integer,
  seen              integer     not null default 0,
  new               integer     not null default 0,
  changed           integer     not null default 0,
  items_scanned     integer     not null default 0,
  pages             integer     not null default 0,
  requests          integer     not null default 0,
  errors            integer     not null default 0,
  parse_errors      integer     not null default 0,
  incomplete_reason text,
  error_message     text,
  constraint crawl_run_kind_ck
    check (kind in ('FULL', 'NEWEST', 'RECONCILE', 'DETAIL', 'WATCHLIST')),
  constraint crawl_run_mode_ck
    check (mode in ('FULL', 'NEWEST', 'RECONCILE')),
  constraint crawl_run_mode_matches_kind_ck
    check (kind not in ('FULL', 'NEWEST', 'RECONCILE') or (mode is not null and mode = kind)),
  constraint crawl_run_partition_ck
    check (partition ~ '^SALE/(FLAT|HOUSE)/[A-Z]{2,8}$'),
  constraint crawl_run_partition_required_ck
    check (kind in ('DETAIL', 'WATCHLIST') or partition is not null),
  constraint crawl_run_status_ck
    check (status in ('RUNNING', 'COMPLETE', 'PARTIAL', 'FAILED')),
  constraint crawl_run_finished_ck
    check ((status = 'RUNNING') = (finished_at is null) and (finished_at is null or finished_at >= started_at)),
  constraint crawl_run_counts_ck
    check (seen >= 0 and new >= 0 and changed >= 0 and items_scanned >= 0 and pages >= 0
           and requests >= 0 and errors >= 0 and parse_errors >= 0
           and (site_total is null or site_total >= 0))
);

create index crawl_run_source_partition_started_idx
  on crawl_run (source, partition, started_at desc);

comment on table crawl_run is 'One crawl, detail-queue or watchlist run of one source.';
comment on column crawl_run.partition is 'Partition key, e.g. SALE/FLAT/MSK; null for DETAIL and WATCHLIST runs.';
comment on column crawl_run.kind is 'FULL | NEWEST | RECONCILE | DETAIL | WATCHLIST.';
comment on column crawl_run.mode is 'Crawl mode; equals kind for crawl runs, the triggering crawl mode (or null) for DETAIL, null for WATCHLIST.';
comment on column crawl_run.status is 'RUNNING | COMPLETE | PARTIAL | FAILED. Only a COMPLETE FULL run marks listings MISSING.';
comment on column crawl_run.site_total is 'Total the site reported.';
comment on column crawl_run.seen is 'Distinct listings accepted by the sink (NEW + CHANGED + UNCHANGED).';
comment on column crawl_run.items_scanned is 'Distinct cards scanned on list pages, in scope or not.';
comment on column crawl_run.requests is 'HTTP requests sent (HttpSession.requestsMade()).';
comment on column crawl_run.errors is 'Failed fetches.';

-- ---------------------------------------------------------------------------------------------
-- listing: one row per (source, external_id). Null means unknown; values are never overwritten
-- with null.
-- ---------------------------------------------------------------------------------------------
create table listing (
  id                    bigserial     primary key,
  source                text          not null,
  external_id           text          not null,
  url                   text          not null,
  partition_key         text,
  offer_type            text          not null default 'SALE',
  property_type         text          not null,
  property_subtype      text,
  title                 text,
  disposition           text,
  floor_np              integer,
  floors_total          integer,
  underground_floors    integer,
  top_floor             text,
  top_floor_evidence    text,
  usable_area_m2        numeric(10, 2),
  land_area_m2          numeric(12, 2),
  locality_text         text,
  city                  text,
  district              text,
  region                text,
  postcode              text,
  location              geography(Point, 4326),
  agency_name           text,
  agency_ref            text,
  seller_kind           text,
  seller_group_hash     text,
  price_czk             bigint,
  price_on_request      boolean       not null default false,
  price_note            text,
  status                text          not null default 'ACTIVE',
  reserved              boolean       not null default false,
  first_seen_at         timestamptz   not null,
  last_seen_at          timestamptz   not null,
  missing_since         timestamptz,
  missing_complete_runs integer       not null default 0,
  removed_at            timestamptz,
  removal_evidence      text,
  source_created_at     timestamptz,
  expires_at            timestamptz,
  detail_fetched_at     timestamptz,
  last_detail_status    text,
  relist_count          integer       not null default 0,
  constraint listing_source_external_id_uq unique (source, external_id),
  constraint listing_partition_key_ck
    check (partition_key ~ '^SALE/(FLAT|HOUSE)/[A-Z]{2,8}$'),
  constraint listing_offer_type_ck check (offer_type in ('SALE')),
  constraint listing_property_type_ck check (property_type in ('FLAT', 'HOUSE', 'UNKNOWN')),
  constraint listing_disposition_ck
    check (disposition ~ '^([1-9][0-9]?\+(kk|[1-9][0-9]?)|atyp|garsoniera)$'),
  constraint listing_floors_ck
    check ((floors_total is null or floors_total > 0)
           and (underground_floors is null or underground_floors >= 0)),
  constraint listing_top_floor_ck check (top_floor in ('YES', 'NO', 'UNKNOWN')),
  constraint listing_top_floor_evidence_ck
    check (top_floor_evidence is null
           or (top_floor_evidence in ('fields', 'text') and top_floor in ('YES', 'NO'))),
  constraint listing_area_ck
    check ((usable_area_m2 is null or usable_area_m2 > 0)
           and (land_area_m2 is null or land_area_m2 > 0)),
  constraint listing_postcode_ck check (postcode ~ '^[0-9]{5}$'),
  constraint listing_seller_kind_ck check (seller_kind in ('AGENCY', 'PRIVATE', 'UNKNOWN')),
  constraint listing_price_ck
    check ((price_czk is null or price_czk >= 0)
           and not (price_on_request and price_czk is not null)),
  constraint listing_status_ck
    check (status in ('ACTIVE', 'MISSING', 'REMOVED', 'SOLD_CONFIRMED')),
  constraint listing_missing_since_ck check (status <> 'MISSING' or missing_since is not null),
  constraint listing_removed_at_ck
    check (status not in ('REMOVED', 'SOLD_CONFIRMED') or removed_at is not null),
  constraint listing_seen_ck check (last_seen_at >= first_seen_at),
  constraint listing_counters_ck check (missing_complete_runs >= 0 and relist_count >= 0),
  constraint listing_last_detail_status_ck
    check (last_detail_status in ('ACTIVE', 'INACTIVE', 'NOT_FOUND', 'SOLD', 'ERROR'))
);

create index listing_source_partition_status_idx on listing (source, partition_key, status);
create index listing_location_gix on listing using gist (location);

comment on table listing is 'One listing of one source. No personal data: no person names, phones or e-mails.';
comment on column listing.partition_key is 'Partition that covers it, e.g. SALE/FLAT/MSK; null = only the watchlist covers it (never marked MISSING).';
comment on column listing.disposition is 'Canonical: N+kk, N+M, atyp or garsoniera.';
comment on column listing.floor_np is 'Flats: floor as NP (ground floor = 1).';
comment on column listing.floors_total is 'Above-ground floors of the building.';
comment on column listing.top_floor is 'Flats: YES | NO | UNKNOWN, computed when a detail is applied.';
comment on column listing.top_floor_evidence is 'fields (floor_np = floors_total) | text (description phrase); null when UNKNOWN.';
comment on column listing.district is 'Okres in Česká pošta spelling.';
comment on column listing.region is 'Region code, MSK for Moravskoslezský kraj.';
comment on column listing.location is 'WGS84 point, ST_MakePoint(lon, lat).';
comment on column listing.agency_name is 'Agency (legal entity) name; never a person.';
comment on column listing.agency_ref is 'Normalised agency reference (číslo zakázky) for cross-source matching.';
comment on column listing.seller_group_hash is 'HMAC-SHA256 pseudonym of a seller grouping ID (bazos phone_id); never the raw ID.';
comment on column listing.price_czk is 'Current asking price in CZK; null when on request or never observed.';
comment on column listing.status is 'ACTIVE | MISSING | REMOVED | SOLD_CONFIRMED.';
comment on column listing.reserved is 'The source shows the listing as reserved (status stays ACTIVE).';
comment on column listing.missing_complete_runs is 'COMPLETE FULL runs in a row that did not see it.';
comment on column listing.removed_at is 'When it left the market: source date, else missing_since, else detection time.';
comment on column listing.removal_evidence is 'How removal or sale was established (RemovalEvidence constants).';
comment on column listing.last_detail_status is 'Last DetailResult: ACTIVE | INACTIVE | NOT_FOUND | SOLD | ERROR.';
comment on column listing.relist_count is 'Times it came back after REMOVED.';

-- ---------------------------------------------------------------------------------------------
-- listing_price: one row per observed change of (price_czk, price_on_request).
-- ---------------------------------------------------------------------------------------------
create table listing_price (
  listing_id       bigint      not null references listing (id) on delete cascade,
  observed_at      timestamptz not null,
  price_czk        bigint,
  price_on_request boolean     not null,
  constraint listing_price_pk primary key (listing_id, observed_at),
  constraint listing_price_value_ck
    check ((price_czk is null or price_czk >= 0) and price_on_request = (price_czk is null))
);

-- Serves "latest price per listing" (DISTINCT ON (listing_id) ... ORDER BY listing_id, observed_at DESC).
create index listing_price_listing_observed_desc_idx on listing_price (listing_id, observed_at desc);

comment on table listing_price is 'Price history: a row only when (price_czk, price_on_request) changes.';

-- ---------------------------------------------------------------------------------------------
-- listing_detail: the last detail payload, kept for re-parsing.
-- ---------------------------------------------------------------------------------------------
create table listing_detail (
  listing_id       bigint      primary key references listing (id) on delete cascade,
  fetched_at       timestamptz not null,
  payload          jsonb       not null,
  description_text text,
  constraint listing_detail_payload_ck check (jsonb_typeof(payload) = 'object')
);

comment on column listing_detail.payload is 'Selected, sanitised source fields (no personal data), at most 64 KiB; {} if none.';
comment on column listing_detail.description_text is 'Listing description after central redaction of personal data.';

-- ---------------------------------------------------------------------------------------------
-- watchlist: listings picked by hand or from a Claude session; refreshed every 4 h.
-- ---------------------------------------------------------------------------------------------
create table watchlist (
  listing_id bigint      primary key references listing (id) on delete cascade,
  added_at   timestamptz not null default now(),
  added_via  text        not null default 'api',
  note       text,
  active     boolean     not null default true,
  constraint watchlist_added_via_ck check (added_via ~ '^[a-z][a-z0-9-]{0,31}$'),
  constraint watchlist_note_ck check (note is null or char_length(note) <= 2000)
);

comment on column watchlist.added_via is 'api | claude-session | …';

-- ---------------------------------------------------------------------------------------------
-- interest_profile: the interest filter, written from the environment on every startup.
-- Null or empty = no limit.
-- ---------------------------------------------------------------------------------------------
create table interest_profile (
  property_type         text    primary key,
  max_price_czk         bigint,
  min_area_m2           numeric(10, 2),
  min_land_m2           numeric(12, 2),
  dispositions          text[]  not null default '{}',
  districts             text[]  not null default '{}',
  top_floor_only        boolean not null default false,
  include_unknown_floor boolean not null default true,
  constraint interest_profile_type_ck check (property_type in ('FLAT', 'HOUSE')),
  constraint interest_profile_limits_ck
    check ((max_price_czk is null or max_price_czk > 0)
           and (min_area_m2 is null or min_area_m2 > 0)
           and (min_land_m2 is null or min_land_m2 > 0))
);

comment on column interest_profile.dispositions is 'Canonical dispositions; empty = any.';
comment on column interest_profile.districts is 'Okresy (Česká pošta spelling); empty = all of MSK.';
comment on column interest_profile.top_floor_only is 'Flats only: keep top_floor = YES (plus UNKNOWN if include_unknown_floor).';
