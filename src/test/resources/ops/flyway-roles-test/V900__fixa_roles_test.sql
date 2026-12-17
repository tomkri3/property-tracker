-- DbRolesIT only: what a later migration does, run as tracker_app after db/migrate-roles.sh.
alter table listing add column fixa_roles_test text;
drop view if exists v_removed_listings;
create view v_removed_listings as select id as listing_id from listing;
create view v_fixa_roles_new as select id, fixa_roles_test from listing;
