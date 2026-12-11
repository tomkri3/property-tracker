"""Market overview: counts and median asking prices of active listings."""

from spec import Card, Dashboard, Stack, Text, bar_viz, percent, rows, table_viz

NAME = "Market overview"

ACTIVE_FLATS = Card(
    name="Market: active flats",
    display="scalar",
    sql="select count(*) as \"Active flats\" from v_rpt_listings"
    " where status = 'ACTIVE' and property_type = 'FLAT'",
)

ACTIVE_HOUSES = Card(
    name="Market: active houses",
    display="scalar",
    sql="select count(*) as \"Active houses\" from v_rpt_listings"
    " where status = 'ACTIVE' and property_type = 'HOUSE'",
)

ON_REQUEST_SHARE = Card(
    name="Market: price on request share",
    display="scalar",
    description="Share of active listings that show no price (price on request).",
    sql="select (count(*) filter (where price_on_request))::numeric / nullif(count(*), 0)"
    " as \"Price on request\" from v_rpt_listings where status = 'ACTIVE'",
    viz={"column_settings": percent("Price on request")},
)

NEW_7_DAYS = Card(
    name="Market: new listings in the last 7 days",
    display="scalar",
    description="Listings the tracker saw for the first time in the last 7 days.",
    sql="select count(*) as \"New in 7 days\" from v_rpt_listings"
    " where first_seen_at > now() - interval '7 days'",
)

BY_TYPE = Card(
    name="Market: active listings by type and source",
    description="Active listings per type and source, with the price-on-request share.",
    sql="""
select
  property_type                                                          as "Type",
  source                                                                 as "Source",
  count(*)                                                               as "Active",
  count(*) filter (where price_on_request)                               as "On request",
  (count(*) filter (where price_on_request))::numeric / count(*)         as "On request share",
  round(percentile_cont(0.5) within group (order by price_czk))::bigint  as "Median price (CZK)",
  round(percentile_cont(0.5) within group (order by price_per_m2))::bigint
                                                                         as "Median CZK/m²"
from v_rpt_listings
where status = 'ACTIVE'
group by property_type, source
order by property_type, source
""",
    viz=table_viz(links=(), columns={"On request share": {"number_style": "percent",
                                                          "decimals": 1}}),
)

PROPERTIES_BY_TYPE = Card(
    name="Market: active listings vs properties by type",
    requires="v_property",
    description="Active listings against active properties (one flat or house, however many"
    " listings show it): the supply without duplicates across sites. A property is active while"
    " one of its listings is active or missing.",
    sql="""
with l as (
  select coalesce(property_type, 'All') as t, count(*) as n
  from v_rpt_listings
  where status = 'ACTIVE' and property_type in ('FLAT', 'HOUSE')
  group by rollup (property_type)
),
p as (
  select
    coalesce(property_type, 'All')                                          as t,
    count(*)                                                                as n,
    count(*) filter (where cardinality(sources) > 1)                        as multi,
    round(percentile_cont(0.5) within group (order by best_price_czk))::bigint
                                                                            as median_best
  from v_property
  where status = 'ACTIVE' and property_type in ('FLAT', 'HOUSE')
  group by rollup (property_type)
)
select
  p.t                                                   as "Type",
  l.n                                                   as "Active listings",
  p.n                                                   as "Active properties",
  p.multi                                               as "On 2+ sites",
  round(l.n::numeric / nullif(p.n, 0), 2)               as "Listings per property",
  p.median_best                                         as "Median best price (CZK)"
from p
left join l on l.t = p.t
order by p.t = 'All', p.t
""",
    viz=table_viz(links=()),
)

FLATS_BY_DISTRICT_CHART = Card(
    name="Market: flats, median CZK/m² by district",
    display="bar",
    sql="""
select
  coalesce(district, '(unknown)')                                         as "District",
  round(percentile_cont(0.5) within group (order by price_per_m2))::bigint as "Median CZK/m²"
from v_rpt_listings
where status = 'ACTIVE' and property_type = 'FLAT'
group by 1
order by 2 desc
""",
    viz=bar_viz(["District"], ["Median CZK/m²"]),
)

HOUSES_BY_DISTRICT_CHART = Card(
    name="Market: houses, median price by district",
    display="bar",
    sql="""
select
  coalesce(district, '(unknown)')                                        as "District",
  round(percentile_cont(0.5) within group (order by price_czk))::bigint  as "Median price (CZK)"
from v_rpt_listings
where status = 'ACTIVE' and property_type = 'HOUSE'
group by 1
order by 2 desc
""",
    viz=bar_viz(["District"], ["Median price (CZK)"]),
)

FLATS_BY_DISTRICT_DISPOSITION = Card(
    name="Market: flats by district and disposition",
    description="Active flats: median asking price, CZK/m² and usable area per okres and"
    " disposition.",
    sql="""
select
  coalesce(district, '(unknown)')                                          as "District",
  coalesce(disposition, '(unknown)')                                       as "Disposition",
  count(*)                                                                 as "Listings",
  round(percentile_cont(0.5) within group (order by price_czk))::bigint    as "Median price (CZK)",
  round(percentile_cont(0.5) within group (order by price_per_m2))::bigint as "Median CZK/m²",
  round(percentile_cont(0.5) within group (order by usable_area_m2))::int  as "Median usable m²"
from v_rpt_listings
where status = 'ACTIVE' and property_type = 'FLAT'
group by 1, 2
order by 1, 2
""",
    viz=table_viz(links=()),
)

HOUSES_BY_DISTRICT = Card(
    name="Market: houses by district",
    description="Active houses: median asking price, CZK/m², usable and land area per okres.",
    sql="""
select
  coalesce(district, '(unknown)')                                          as "District",
  count(*)                                                                 as "Listings",
  round(percentile_cont(0.5) within group (order by price_czk))::bigint    as "Median price (CZK)",
  round(percentile_cont(0.5) within group (order by price_per_m2))::bigint as "Median CZK/m²",
  round(percentile_cont(0.5) within group (order by usable_area_m2))::int  as "Median usable m²",
  round(percentile_cont(0.5) within group (order by land_area_m2))::int    as "Median land m²"
from v_rpt_listings
where status = 'ACTIVE' and property_type = 'HOUSE'
group by 1
order by 1
""",
    viz=table_viz(links=()),
)

BY_CITY = Card(
    name="Market: median asking price by city",
    description="The 25 cities with the most active listings.",
    sql="""
select
  city                                                                     as "City",
  count(*) filter (where property_type = 'FLAT')                           as "Flats",
  round(percentile_cont(0.5) within group (order by price_czk)
        filter (where property_type = 'FLAT'))::bigint                     as "Flats: median price (CZK)",
  round(percentile_cont(0.5) within group (order by price_per_m2)
        filter (where property_type = 'FLAT'))::bigint                     as "Flats: median CZK/m²",
  count(*) filter (where property_type = 'HOUSE')                          as "Houses",
  round(percentile_cont(0.5) within group (order by price_czk)
        filter (where property_type = 'HOUSE'))::bigint                    as "Houses: median price (CZK)",
  round(percentile_cont(0.5) within group (order by price_per_m2)
        filter (where property_type = 'HOUSE'))::bigint                    as "Houses: median CZK/m²"
from v_rpt_listings
where status = 'ACTIVE' and city is not null
group by city
order by count(*) desc, city
limit 25
""",
    viz=table_viz(links=()),
)

NEW_PER_DAY = Card(
    name="Market: new listings per day",
    display="bar",
    description="Listings first seen by the tracker per day (last 90 days). The first crawl"
    " counts every listing that was already online as new; listings already sold when first seen"
    " are left out.",
    sql="""
select
  (first_seen_at at time zone 'Europe/Prague')::date as "Day",
  property_type                                      as "Type",
  count(*)                                           as "New listings"
from v_rpt_listings
where first_seen_at > now() - interval '90 days'
  and not sold_before_tracking
group by 1, 2
order by 1, 2
""",
    viz=bar_viz(["Day", "Type"], ["New listings"], stacked=True),
)

BY_PORTAL_WEEK = Card(
    name="Market: active listings by portal listing week",
    display="bar",
    description="Active listings by the week the portal says they were listed (last 52 weeks):"
    " how old the current supply is.",
    sql="""
select
  date_trunc('week', source_created_at at time zone 'Europe/Prague')::date as "Week listed",
  property_type                                                            as "Type",
  count(*)                                                                 as "Active listings"
from v_rpt_listings
where status = 'ACTIVE' and source_created_at > now() - interval '52 weeks'
group by 1, 2
order by 1, 2
""",
    viz=bar_viz(["Week listed", "Type"], ["Active listings"], stacked=True),
)

NOTE = Text("""\
Medians use active listings only and ignore listings without a price. Okres (district) comes \
from the listing's address. "New listings per day" starts with the first crawl, which counted \
everything already online as new; the chart on the right uses the portal's own listing date \
instead. Back to [Explore listings](<<Explore listings>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Active counts, median asking price and CZK/m² by district, disposition and city.",
    layout=rows(
        [(ACTIVE_FLATS, 6, 3), (ACTIVE_HOUSES, 6, 3), (ON_REQUEST_SHARE, 6, 3),
         (NEW_7_DAYS, 6, 3)],
        [(NOTE, 14, 4), (PROPERTIES_BY_TYPE, 10, 4)],
        [(FLATS_BY_DISTRICT_CHART, 12, 7), (HOUSES_BY_DISTRICT_CHART, 12, 7)],
        [(FLATS_BY_DISTRICT_DISPOSITION, 14, 13),
         Stack(10, ((HOUSES_BY_DISTRICT, 6), (BY_TYPE, 7)))],
        [(BY_CITY, 24, 9)],
        [(NEW_PER_DAY, 12, 7), (BY_PORTAL_WEEK, 12, 7)],
    ),
)
