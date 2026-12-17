-- V4 (FIX-B, after review R1): correctness fixes of the listing table.
--
-- 1. sold_before_tracking: a listing whose first observation already said "sold" (a RE/MAX card
--    with the sold badge, or a watched URL whose first detail is sold). Its removed_at is the day
--    we first saw it, not a sale date, so the reporting views leave it out of removal dates and
--    days on market (and show the flag). Set by the lifecycle; cleared when the listing is seen
--    on the market again (relisted).
-- 2. energy_class_evidence: 'field' (a PENB field of the source) or 'text' (a phrase in the title
--    or description), set exactly with energy_class. Field evidence beats text evidence, and
--    reprocessing re-reads text values from scratch (lifecycle rule 12).
-- 3. Data repairs of values the old code stored: removal dates before the first sighting (an
--    idnes "inactive since" older than our first visit) and negative floors (idnes ranges such as
--    "2.-3. patro" were read as -2).

-- 1. sold before tracking ------------------------------------------------------------------------

alter table listing
  add column sold_before_tracking boolean not null default false;

comment on column listing.sold_before_tracking is
  'True if the first observation already said sold: removed_at is then the first sighting, not a sale date.';

-- SOLD_CONFIRMED rows that were never seen on the market: sold when first seen (removed_at equals
-- first_seen_at, set in the same write) and never relisted. The live rows of this kind (RE/MAX
-- sold cards) also have no price row.
update listing
set sold_before_tracking = true
where status = 'SOLD_CONFIRMED'
  and removed_at = first_seen_at
  and relist_count = 0;

-- removed_at is never before first_seen_at (the lifecycle now takes the later of the two)
update listing
set removed_at = first_seen_at
where removed_at < first_seen_at;

-- 2. energy class evidence -----------------------------------------------------------------------

alter table listing
  add column energy_class_evidence text;

-- Existing classes count as text: reprocess-details then re-reads every one from the stored detail
-- and gives a field value back its 'field' evidence.
update listing
set energy_class_evidence = 'text'
where energy_class is not null;

alter table listing
  add constraint listing_energy_class_evidence_ck
    check ((energy_class is null) = (energy_class_evidence is null)
           and (energy_class_evidence is null or energy_class_evidence in ('field', 'text')));

comment on column listing.energy_class_evidence is 'field | text; set exactly when energy_class is.';

-- 3. negative floors -----------------------------------------------------------------------------

-- idnes "2.-3. patro" (stored -2) and "4.-5. NP" (stored -5): the upper floor of the range, as NP
update listing l
set floor_np = case
                 when f.np is not null then f.np[2]::integer
                 else f.patro[2]::integer + 1
               end
from (
  select d.listing_id,
         regexp_match(d.payload -> 'params' ->> 'Podlaží',
                      '(\d{1,3})\s*\.?\s*[-–]\s*(\d{1,3})\s*\.?\s*NP', 'i') as np,
         regexp_match(d.payload -> 'params' ->> 'Podlaží',
                      '(\d{1,3})\s*\.\s*[-–]\s*(\d{1,3})\s*\.\s*patr', 'i') as patro
  from listing_detail d
) f
where f.listing_id = l.id
  and l.source = 'idnes'
  and l.floor_np < 0
  and (f.np is not null or f.patro is not null);

-- anything still negative is not understood
update listing
set floor_np = null
where floor_np < 0;

alter table listing
  add constraint listing_floor_np_ck check (floor_np is null or floor_np >= 0);
