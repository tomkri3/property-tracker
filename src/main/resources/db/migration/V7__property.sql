-- V7 (P2-A, phase 2): properties. A property is one flat or house, however many listings show it
-- (several sites, re-posts). The matcher (cz.propertytracker.property) sets listing.property_id,
-- explains every assignment in property_match and flags a removal that a later listing of the same
-- property followed (relisted_at, relisted_as_listing_id). Every listing the matcher has seen has a
-- property; a listing that matches nothing has a property of its own. No data is changed here: the
-- first matching run (POST /api/admin/match-properties?full=true, or the hook after a crawl) fills
-- the new columns.
--
-- Distance queries (rule 2) use geography ST_DWithin on listing.location, served by the GiST index
-- listing_location_gix of V1.

create table property (
  id         bigserial   primary key,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

comment on table property is
  'One flat or house; its listings (sites, re-posts) point at it through listing.property_id.';
comment on column property.updated_at is 'Last time the matcher changed its listings.';

alter table listing
  add column property_id            bigint      references property (id) on delete set null,
  add column relisted_at            timestamptz,
  add column relisted_as_listing_id bigint      references listing (id) on delete set null;

alter table listing
  add constraint listing_relisted_self_ck check (relisted_as_listing_id <> id);

create index listing_property_idx on listing (property_id);
create index listing_relisted_as_idx on listing (relisted_as_listing_id)
  where relisted_as_listing_id is not null;

comment on column listing.property_id is
  'The property (flat or house) this listing shows; set by the matcher, null until it ran.';
comment on column listing.relisted_at is
  'REMOVED / SOLD_CONFIRMED only: when a later listing of the same property appeared (within the relist window after removed_at); null = not relisted.';
comment on column listing.relisted_as_listing_id is
  'The later listing that relisted this one (see relisted_at).';

-- ---------------------------------------------------------------------------------------------
-- property_match: why a listing belongs to its property. One row per listing (the current
-- assignment). rule ANCHOR = the listing founded the property (nothing matched, or every candidate
-- conflicted or was ambiguous; evidence says which); the other rules name the listing matched
-- (evidence.matched_listing_id) and the values compared.
-- ---------------------------------------------------------------------------------------------
create table property_match (
  listing_id           bigint       primary key references listing (id) on delete cascade,
  property_id          bigint       not null references property (id) on delete cascade,
  rule                 text         not null,
  confidence           numeric(4, 3) not null,
  evidence             jsonb        not null default '{}',
  matched_at           timestamptz  not null,
  input_hash           text         not null,
  approximate_location boolean      not null default false,
  constraint property_match_rule_ck
    check (rule in ('ANCHOR', 'AGENCY_REF', 'GPS_AREA', 'GPS_APPROX_PRICE', 'CITY_AREA')),
  constraint property_match_confidence_ck check (confidence > 0 and confidence <= 1),
  constraint property_match_evidence_ck check (jsonb_typeof(evidence) = 'object')
);

create index property_match_property_idx on property_match (property_id);

comment on table property_match is
  'Why each listing belongs to its property: rule, confidence and the evidence compared.';
comment on column property_match.rule is
  'ANCHOR (founded the property) | AGENCY_REF | GPS_AREA | GPS_APPROX_PRICE | CITY_AREA.';
comment on column property_match.confidence is
  'ANCHOR 1.0; AGENCY_REF 0.95 (same agency) or 0.90 (within 300 m); GPS_AREA 0.85; GPS_APPROX_PRICE 0.70; CITY_AREA 0.60.';
comment on column property_match.matched_at is 'Last time this assignment changed.';
comment on column property_match.input_hash is
  'Hash of the listing values and settings the assignment used; a different hash marks the listing for re-matching.';
comment on column property_match.approximate_location is
  'The listing''s source gives an approximate location only (tracker.property.approximate-gps-sources).';
