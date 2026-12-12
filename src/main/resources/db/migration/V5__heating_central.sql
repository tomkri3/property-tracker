-- V5 (FIX-C): the heating category CENTRAL, central heating whose fuel is not known
-- (bezrealitky's heating value CENTRAL, "ústřední topení" in text without a fuel). It mirrors
-- cz.propertytracker.source.BuildingFeatures.Heating. Rows stored before keep their values;
-- POST /api/admin/reprocess-details re-reads them (bezrealitky CENTRAL was stored as OTHER).

alter table listing drop constraint listing_heating_ck;

alter table listing
  add constraint listing_heating_ck
    check (heating is null
           or (cardinality(heating) > 0
               and heating <@ array['GAS', 'ELECTRIC', 'HEAT_PUMP', 'SOLID_FUEL', 'DISTRICT',
                                    'SOLAR', 'CENTRAL', 'OTHER']::text[]));

comment on column listing.heating is
  'Heating categories (multi-label): GAS | ELECTRIC | HEAT_PUMP | SOLID_FUEL | DISTRICT | SOLAR | CENTRAL (central heating, fuel unknown) | OTHER; null = unknown.';
