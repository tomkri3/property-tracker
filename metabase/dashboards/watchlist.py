"""Watchlist: listings picked by hand (v_watchlist, owner IW).

The cards use the frozen columns of docs/CONTRACTS.md section 5.3. Until the view exists they are
skipped as pending-view; re-run provision.py once it does.
"""

from spec import FEATURE_COLUMNS, Card, Dashboard, Text, m2_price, rows, table_viz

NAME = "Watchlist"
VIEW = "v_watchlist"

LISTINGS = Card(
    name="Watchlist: watched listings",
    requires=VIEW,
    description="Every active watchlist entry with its current price, status and history.",
    sql=f"""
select
  title                                                       as "Title",
  source                                                      as "Source",
  property_type                                               as "Type",
  status                                                      as "Status",
  price_czk                                                   as "Price (CZK)",
  first_price_czk                                             as "First price (CZK)",
  price_change_pct                                            as "Price change %",
  price_points                                                as "Price points",
  {m2_price()}
                                                              as "CZK/m²",
  city                                                        as "City",
{FEATURE_COLUMNS},
  days_on_market                                              as "Days on market",
  (added_at at time zone 'Europe/Prague')::date               as "Added",
  added_via                                                   as "Added via",
  note                                                        as "Note",
  to_char(last_checked_at at time zone 'Europe/Prague', 'YYYY-MM-DD HH24:MI')
                                                              as "Last checked",
  (removed_at at time zone 'Europe/Prague')::date             as "Removed on",
  removal_evidence                                            as "Evidence",
  array_to_string(flags, ', ')                                as "Flags",
  url
from {VIEW}
order by added_at desc, listing_id
""",
    viz=table_viz(),
)

BY_STATUS = Card(
    name="Watchlist: by status",
    requires=VIEW,
    sql=f"""
select
  status                                          as "Status",
  count(*)                                        as "Listings",
  count(*) filter (where price_change_pct < 0)    as "Cheaper than first seen"
from {VIEW}
group by status
order by status
""",
    viz=table_viz(links=()),
)

NOTE = Text("""\
## Watchlist
Listings you picked yourself, from any supported portal. Add one in the \
[web UI](%WEB_BASE_URL%/watchlist), with `POST /api/watchlist {"url": "…", "note": "…"}` on the \
tracker API (bearer token `TRACKER_API_TOKEN` from `.env`) or through MCP; the tracker refreshes \
them once a day (06:30). Back to [Explore listings](<<Explore listings>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Listings on the watchlist with price and status history.",
    layout=rows(
        [(NOTE, 16, 4), (BY_STATUS, 8, 4)],
        [(LISTINGS, 24, 12)],
    ),
)
