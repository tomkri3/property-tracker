-- V8 (P2-FIX-W): a daily budget for the live page fetches that adding a listing to the watchlist
-- causes (web form, Watch button, REST, MCP). One row per Europe/Prague day (tracker.crawl.zone);
-- the count survives a restart, so the limit cannot be bypassed by restarting the scraper. The
-- limit itself is tracker.watchlist.max-fetches-per-day (WATCHLIST_MAX_FETCHES_PER_DAY).
-- Old rows are harmless (one per day); WatchlistRepository deletes those older than 60 days.

create table watchlist_fetch_budget (
  day     date    primary key,
  fetches integer not null default 0,
  constraint watchlist_fetch_budget_ck check (fetches >= 0)
);

comment on table watchlist_fetch_budget is
  'Live detail fetches caused by watchlist adds, per local (Europe/Prague) day; see WATCHLIST_MAX_FETCHES_PER_DAY.';
