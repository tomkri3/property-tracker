-- V13: building plots (property type LAND).
--
-- Widens the CHECKs that list the property types so that sale/land partitions can be stored:
-- crawl_run.partition and listing.partition_key (SALE/(FLAT|HOUSE|LAND)/<region>),
-- listing.property_type and interest_profile.property_type. No interest_profile row is added for
-- LAND here, so the interest and inbox views (which join on it) keep ignoring plots.
-- listing.removal_evidence has no CHECK (the values are RemovalEvidence constants), so the new
-- bezrealitky_inactive value needs nothing here.

alter table crawl_run drop constraint crawl_run_partition_ck;
alter table crawl_run add constraint crawl_run_partition_ck
  check (partition ~ '^SALE/(FLAT|HOUSE|LAND)/[A-Z]{2,8}$');

alter table listing drop constraint listing_partition_key_ck;
alter table listing add constraint listing_partition_key_ck
  check (partition_key ~ '^SALE/(FLAT|HOUSE|LAND)/[A-Z]{2,8}$');

alter table listing drop constraint listing_property_type_ck;
alter table listing add constraint listing_property_type_ck
  check (property_type in ('FLAT', 'HOUSE', 'LAND', 'UNKNOWN'));

alter table interest_profile drop constraint interest_profile_type_ck;
alter table interest_profile add constraint interest_profile_type_ck
  check (property_type in ('FLAT', 'HOUSE', 'LAND'));
