-- V3 (FEAT, after the phase-1 integration): building features of a listing. Filled when a detail
-- is applied (lifecycle rule 12, docs/CONTRACTS.md §3) and by POST /api/admin/reprocess-details
-- from the stored listing_detail. Null = never read; null never overwrites a stored value. The
-- enum-like values mirror cz.propertytracker.source.BuildingFeatures; evidence is 'field' (a
-- structured field of the source) or 'text' (a phrase in the title or description), and field
-- evidence beats text evidence.

alter table listing
  add column heating                 text[],
  add column heating_raw             text,
  add column heating_evidence        text,
  add column insulation              text,
  add column insulation_evidence     text,
  add column reconstructed           text,
  add column reconstruction_year     integer,
  add column reconstruction_evidence text,
  add column building_condition      text,
  add column building_condition_raw  text,
  add column energy_class            text;

alter table listing
  add constraint listing_heating_ck
    check (heating is null
           or (cardinality(heating) > 0
               and heating <@ array['GAS', 'ELECTRIC', 'HEAT_PUMP', 'SOLID_FUEL', 'DISTRICT',
                                    'SOLAR', 'OTHER']::text[])),
  add constraint listing_heating_evidence_ck
    check ((heating is null) = (heating_evidence is null)
           and (heating_evidence is null or heating_evidence in ('field', 'text'))
           and (heating_raw is null or heating is not null)),
  add constraint listing_insulation_ck
    check (insulation in ('YES', 'NO', 'UNKNOWN')),
  add constraint listing_insulation_evidence_ck
    check ((insulation_evidence is null and (insulation is null or insulation = 'UNKNOWN'))
           or (insulation_evidence in ('field', 'text') and insulation in ('YES', 'NO'))),
  add constraint listing_reconstructed_ck
    check (reconstructed in ('YES', 'NO', 'UNKNOWN')),
  add constraint listing_reconstruction_evidence_ck
    check ((reconstruction_evidence is null
            and (reconstructed is null or reconstructed = 'UNKNOWN'))
           or (reconstruction_evidence in ('field', 'text') and reconstructed in ('YES', 'NO'))),
  add constraint listing_reconstruction_year_ck
    check (reconstruction_year is null
           or (reconstructed = 'YES' and reconstruction_year between 1800 and 2100)),
  add constraint listing_building_condition_ck
    check (building_condition in ('NEW_BUILD', 'VERY_GOOD', 'GOOD', 'AFTER_RECONSTRUCTION',
                                  'BEFORE_RECONSTRUCTION', 'NEEDS_WORK', 'UNDER_CONSTRUCTION',
                                  'DEMOLITION', 'OTHER')),
  add constraint listing_building_condition_raw_ck
    check (building_condition_raw is null or building_condition is not null),
  add constraint listing_energy_class_ck
    check (energy_class ~ '^[A-G]$');

comment on column listing.heating is
  'Heating categories (multi-label): GAS | ELECTRIC | HEAT_PUMP | SOLID_FUEL | DISTRICT | SOLAR | OTHER; null = unknown.';
comment on column listing.heating_raw is
  'The source''s heating value(s), e.g. "ústřední - dálkové"; for text evidence the matched phrases.';
comment on column listing.heating_evidence is 'field | text; set exactly when heating is.';
comment on column listing.insulation is
  'YES (insulated, also partly) | NO | UNKNOWN (detail read, nothing said); null = no detail read yet.';
comment on column listing.insulation_evidence is 'field | text with YES or NO, else null.';
comment on column listing.reconstructed is
  'YES (any reconstruction, also partial) | NO | UNKNOWN; null = no detail read yet.';
comment on column listing.reconstruction_year is 'Latest reconstruction year the source names; only with YES.';
comment on column listing.reconstruction_evidence is 'field | text with YES or NO, else null.';
comment on column listing.building_condition is
  'NEW_BUILD | VERY_GOOD | GOOD | AFTER_RECONSTRUCTION | BEFORE_RECONSTRUCTION | NEEDS_WORK | UNDER_CONSTRUCTION | DEMOLITION | OTHER (from a field).';
comment on column listing.building_condition_raw is 'The source''s condition value, e.g. "po rekonstrukci".';
comment on column listing.energy_class is 'PENB class A-G.';
