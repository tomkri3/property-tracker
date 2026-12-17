-- V2 (CCR-4, package W1, before the contract freeze): listing.top_floor_evidence may also be
-- 'inconsistent' with top_floor UNKNOWN (floor_np > floors_total), so the classifier's reason is
-- kept instead of dropped. 'fields' and 'text' stay allowed with YES or NO (the description rule
-- gives YES with 'text').

alter table listing drop constraint listing_top_floor_evidence_ck;

alter table listing add constraint listing_top_floor_evidence_ck
  check (top_floor_evidence is null
         or (top_floor_evidence in ('fields', 'text') and top_floor in ('YES', 'NO'))
         or (top_floor_evidence = 'inconsistent' and top_floor = 'UNKNOWN'));

comment on column listing.top_floor_evidence is
  'fields (both floor numbers) | text (description phrase) with YES/NO; inconsistent with UNKNOWN (floor_np > floors_total); else null.';
