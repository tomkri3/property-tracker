-- V6 (FIX-D, re-review items 5-7). V5 is FIX-C's. Every statement can run again without changing
-- anything (the repairs only touch rows that still need them).
--
-- 1. last_detail_status NOT_SALE: a crawled listing whose detail page turned out to be no sale (a
--    rental filed under sales). The fetch is recorded (detail_fetched_at), so the detail queue does
--    not take it again, and v_interest_listings leaves it out. Before, the page was an ERROR and
--    the listing was fetched again on every detail run.
-- 2. removed_at is never before last_seen_at: a source date ("inactive since") older than the last
--    crawl that still listed the listing is replaced by that sighting (the lifecycle now takes the
--    later of the two; before, only first_seen_at was a floor).
-- 3. sold_before_tracking also means "gone before tracking": a watched URL whose first detail was
--    already inactive or not found was never on the market while tracked either.

-- 1. NOT_SALE ------------------------------------------------------------------------------------

alter table listing drop constraint if exists listing_last_detail_status_ck;
alter table listing add constraint listing_last_detail_status_ck
  check (last_detail_status in ('ACTIVE', 'INACTIVE', 'NOT_FOUND', 'SOLD', 'ERROR', 'NOT_SALE'));

comment on column listing.last_detail_status is
  'Last DetailResult: ACTIVE | INACTIVE | NOT_FOUND | SOLD | ERROR | NOT_SALE (the page is no sale; recorded, not fetched again).';

-- 2. removed_at never before the last sighting ------------------------------------------------------
-- Only REMOVED rows: a REMOVED listing that a crawl sees again is revived (removed_at cleared), so
-- a removal date before last_seen_at can only come from a source date. A SOLD_CONFIRMED listing
-- keeps being seen as a sold card after its removal date, which is right. The evidence follows the
-- lifecycle rule: expired when the listing had expired by the new removal date.

update listing
set removed_at = last_seen_at,
    removal_evidence = case when expires_at is not null and expires_at <= last_seen_at
                            then 'expired' else removal_evidence end
where status = 'REMOVED'
  and removed_at < last_seen_at;

-- 3. gone before tracking --------------------------------------------------------------------------
-- A listing only the watchlist knows (partition_key null), REMOVED, never relisted, and without a
-- stored detail: no Active detail was ever applied (an Active detail always stores one), so its
-- first observation was the removal.

update listing l
set sold_before_tracking = true
where l.status = 'REMOVED'
  and l.partition_key is null
  and l.relist_count = 0
  and not l.sold_before_tracking
  and not exists (select 1 from listing_detail d where d.listing_id = l.id);

comment on column listing.sold_before_tracking is
  'True if the first observation already said sold, inactive or not found: removed_at is then the first sighting, not a removal date.';
