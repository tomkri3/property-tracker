"""Crawl health: did the crawls run, finish and see the whole site? (v_crawl_health, crawl_run)"""

from spec import Card, Dashboard, Text, rows, table_viz

NAME = "Crawl health"

LAST_RUNS = Card(
    name="Crawl health: last run per source and partition",
    description="From v_crawl_health: the last run per source, partition and kind, and the last"
    " COMPLETE one.",
    sql="""
select
  source                                                          as "Source",
  coalesce(partition, '-')                                        as "Partition",
  kind                                                            as "Kind",
  last_status                                                     as "Last status",
  to_char(last_started_at at time zone 'Europe/Prague', 'YYYY-MM-DD HH24:MI')
                                                                  as "Started",
  round((extract(epoch from (last_finished_at - last_started_at)) / 60.0)::numeric, 1)
                                                                  as "Duration (min)",
  last_site_total                                                 as "Site total",
  last_items_scanned                                              as "Scanned",
  last_seen                                                       as "Seen",
  last_coverage_pct                                               as "Coverage %",
  last_new                                                        as "New",
  last_changed                                                    as "Changed",
  last_requests                                                   as "Requests",
  last_errors                                                     as "Errors",
  last_parse_errors                                               as "Parse errors",
  hours_since_complete                                            as "Hours since COMPLETE",
  runs_24h                                                        as "Runs 24 h",
  failed_24h                                                      as "Failed 24 h",
  coalesce(last_incomplete_reason, last_error_message)            as "Problem"
from v_crawl_health
order by source, partition nulls last, kind
""",
    viz=table_viz(links=()),
)

RECENT_RUNS = Card(
    name="Crawl health: recent runs",
    description="The last 50 runs of any source, newest first.",
    sql="""
select
  id                                                                         as "Run",
  source                                                                     as "Source",
  coalesce(partition, '-')                                                   as "Partition",
  kind                                                                       as "Kind",
  status                                                                     as "Status",
  to_char(started_at at time zone 'Europe/Prague', 'YYYY-MM-DD HH24:MI')     as "Started",
  round((extract(epoch from (coalesce(finished_at, now()) - started_at)) / 60.0)::numeric, 1)
                                                                             as "Duration (min)",
  site_total                                                                 as "Site total",
  items_scanned                                                              as "Scanned",
  seen                                                                       as "Seen",
  case when site_total > 0 then round(100.0 * items_scanned / site_total, 1) end
                                                                             as "Coverage %",
  new                                                                        as "New",
  changed                                                                    as "Changed",
  pages                                                                      as "Pages",
  requests                                                                   as "Requests",
  errors                                                                     as "Errors",
  parse_errors                                                               as "Parse errors",
  coalesce(incomplete_reason, error_message)                                 as "Problem"
from crawl_run
order by started_at desc, id desc
limit 50
""",
    viz=table_viz(links=()),
)

PER_DAY = Card(
    name="Crawl health: runs per day",
    description="Runs, outcomes, requests and error rate per day and source (last 30 days).",
    sql="""
select
  (started_at at time zone 'Europe/Prague')::date                         as "Day",
  source                                                                  as "Source",
  count(*)                                                                as "Runs",
  count(*) filter (where status = 'COMPLETE')                             as "Complete",
  count(*) filter (where status = 'PARTIAL')                              as "Partial",
  count(*) filter (where status = 'FAILED')                               as "Failed",
  sum(requests)                                                           as "Requests",
  sum(errors)                                                             as "Errors",
  sum(parse_errors)                                                       as "Parse errors",
  round(100.0 * sum(errors) / nullif(sum(requests), 0), 2)                as "Error rate %"
from crawl_run
where started_at > now() - interval '30 days'
group by 1, 2
order by 1 desc, 2
""",
    viz=table_viz(links=()),
)

LISTINGS_BY_STATUS = Card(
    name="Crawl health: listings by source and status",
    description="Stored listings per source, type and status, and how many have their detail"
    " page fetched (floor, GPS) yet.",
    sql="""
select
  source                                                       as "Source",
  property_type                                                as "Type",
  status                                                       as "Status",
  count(*)                                                     as "Listings",
  count(detail_fetched_at)                                     as "Detail fetched",
  count(lat)                                                   as "With GPS",
  to_char(max(last_seen_at) at time zone 'Europe/Prague', 'YYYY-MM-DD HH24:MI')
                                                               as "Last seen"
from v_rpt_listings
group by 1, 2, 3
order by 1, 2, 3
""",
    viz=table_viz(links=()),
)

NOTE = Text("""\
**Status:** COMPLETE = the crawl saw (within tolerance) as many listings as the site reports; \
PARTIAL = it stopped early or saw too few, so nothing is marked missing; FAILED = it broke off. \
*Coverage %* is scanned vs the site's total. DETAIL runs fetch detail pages (floor, GPS) for new \
listings. Back to [Explore listings](<<Explore listings>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Last runs per source, seen vs site total, errors and duration.",
    layout=rows(
        [(NOTE, 24, 2)],
        [(LAST_RUNS, 24, 7)],
        [(RECENT_RUNS, 24, 10)],
        [(PER_DAY, 12, 8), (LISTINGS_BY_STATUS, 12, 8)],
    ),
)
