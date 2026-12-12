-- V12 (phase 3): the "Changes" page.
--
-- listing_event: status and reservation changes of a listing, written by the lifecycle
-- (ListingRepository.update and reconcileReserved) at the moment the stored value changes. It is
-- keyed by LISTING, not by property: property ids are rebuilt by the matching run, listing ids never
-- change; the page joins v_property at read time.
--
--   kind            old_value                  new_value
--   RESERVED        -                          -            reserved went false -> true
--   UNRESERVED      -                          -            reserved went true -> false
--   REMOVED         previous status            removal_evidence (REMOVED from ACTIVE or MISSING)
--   SOLD_CONFIRMED  previous status            removal_evidence (RE/MAX sold badge)
--   RELISTED        status before              status after (the listing came back: rule 8)
--
-- Price changes are NOT stored here: listing_price already is the history. A property-level
-- re-post (listing.relisted_at) is read from the listing table too.
--
-- approximate: the row was backfilled from the columns that exist; occurred_at is then removed_at
-- (the source's own date when it gave one, else the detection time), not the detection time.
-- Not backfilled, because there is no honest timestamp: reservations (only the current flag is
-- stored), same-listing relists (only the count), and removals of listings sold or gone before
-- tracking (their removed_at is the first sighting).

create table listing_event (
  id          bigserial   primary key,
  listing_id  bigint      not null references listing (id) on delete cascade,
  occurred_at timestamptz not null,
  kind        text        not null,
  old_value   text,
  new_value   text,
  approximate boolean     not null default false,
  constraint listing_event_kind_ck
    check (kind in ('RESERVED', 'UNRESERVED', 'REMOVED', 'SOLD_CONFIRMED', 'RELISTED'))
);

create index listing_event_time_idx on listing_event (occurred_at desc);
create index listing_event_listing_idx on listing_event (listing_id);

comment on table listing_event is
  'Status and reservation changes of listings (Changes page); price changes are in listing_price.';

insert into listing_event (listing_id, occurred_at, kind, old_value, new_value, approximate)
select id, removed_at, status, null, removal_evidence, true
from listing
where status in ('REMOVED', 'SOLD_CONFIRMED')
  and removed_at is not null
  and not sold_before_tracking;
