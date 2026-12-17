-- R__40: bazos seller statistics (package bazos). Repeatable: Flyway reapplies it whenever it changes.
-- Rules (docs/CONTRACTS.md section 5): a view selects only from tables, never from another view;
-- drop + create so the file can change; no grants and no role names here.

-- ---------------------------------------------------------------------------------------------
-- v_bazos_seller_stats: one row per bazos seller group (seller_group_hash = the salted hash of the
-- seller's phone ID, else of the user ID; docs/PLAN.md 10.4) with at least one ACTIVE listing in
-- Moravskoslezsky kraj. The seller's name is never stored, so the group is all we know.
--   active_listings: ACTIVE MSK bazos listings of the group (also per type).
--   declared_agency / declared_private: how many of them the adapter classified from the label and
--     the ad text (seller_kind).
--   inferred_kind: AGENCY when the group has 3 or more active listings (one agency used 21 user IDs
--     but one phone ID); otherwise AGENCY if any listing was classified AGENCY, else PRIVATE if any
--     was classified PRIVATE, else UNKNOWN.
--   inferred_evidence: 'ad_count' (3 or more active listings), 'declared' (from seller_kind) or
--     null (UNKNOWN).
--   agency_name: a company name the label carried (the alphabetically last one if several).
-- ---------------------------------------------------------------------------------------------
drop view if exists v_bazos_seller_stats;
create view v_bazos_seller_stats as
select
  l.seller_group_hash,
  count(*)::integer                                               as active_listings,
  count(*) filter (where l.property_type = 'FLAT')::integer       as active_flats,
  count(*) filter (where l.property_type = 'HOUSE')::integer      as active_houses,
  count(*) filter (where l.seller_kind = 'AGENCY')::integer       as declared_agency,
  count(*) filter (where l.seller_kind = 'PRIVATE')::integer      as declared_private,
  case
    when count(*) >= 3 then 'AGENCY'
    when bool_or(l.seller_kind = 'AGENCY') then 'AGENCY'
    when bool_or(l.seller_kind = 'PRIVATE') then 'PRIVATE'
    else 'UNKNOWN'
  end                                                             as inferred_kind,
  case
    when count(*) >= 3 then 'ad_count'
    when bool_or(l.seller_kind in ('AGENCY', 'PRIVATE')) then 'declared'
  end                                                             as inferred_evidence,
  max(l.agency_name)                                              as agency_name,
  min(l.first_seen_at)                                            as first_seen_at,
  max(l.last_seen_at)                                             as last_seen_at
from listing l
where l.source = 'bazos'
  and l.status = 'ACTIVE'
  and l.region = 'MSK'
  and l.seller_group_hash is not null
group by l.seller_group_hash;
