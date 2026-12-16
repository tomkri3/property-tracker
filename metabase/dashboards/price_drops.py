"""Price drops: listings whose latest price is below the first price the tracker saw."""

from spec import PROPERTY_TYPES, Card, Dashboard, Filter, Tag, Text, m2_price, rows, table_viz

NAME = "Price drops"

TYPE_TAG = Tag("property_type", "Property type", "text")
TYPE_CLAUSE = "[[and property_type = upper({{property_type}})]]"

# latest_price_czk is the price of the latest listing_price row (null when that row is "on
# request"); first_price_czk the earliest numeric one.
DROPS_WHERE = f"""
where latest_price_czk < first_price_czk
  {TYPE_CLAUSE}
"""

COUNT = Card(
    name="Price drops: listings with a drop",
    display="scalar",
    sql=f'select count(*) as "Listings with a price drop" from v_rpt_listings {DROPS_WHERE}',
    tags=(TYPE_TAG,),
)

DROPS = Card(
    name="Price drops: biggest drops",
    description="Listings whose latest asking price is below the first one, biggest % first."
    " CZK/m²: of usable area, for plots of plot area.",
    sql=f"""
select
  title                                                                 as "Title",
  property_type                                                         as "Type",
  disposition                                                           as "Disposition",
  city                                                                  as "City",
  first_price_czk                                                       as "First price (CZK)",
  latest_price_czk                                                      as "Current price (CZK)",
  first_price_czk - latest_price_czk                                    as "Drop (CZK)",
  round(100.0 * (first_price_czk - latest_price_czk) / first_price_czk, 1)
                                                                        as "Drop %",
  {m2_price()}
                                                                        as "CZK/m²",
  price_points                                                          as "Price points",
  (latest_price_observed_at at time zone 'Europe/Prague')::date         as "Last change",
  (first_seen_at at time zone 'Europe/Prague')::date                    as "First seen",
  status                                                                as "Status",
  url
from v_rpt_listings
{DROPS_WHERE}
order by "Drop %" desc, "Drop (CZK)" desc
""",
    tags=(TYPE_TAG,),
    viz=table_viz(),
)

CHANGES_PER_DAY = Card(
    name="Price drops: price changes per day",
    display="bar",
    description="Price changes the crawls observed per day (a listing's first price not"
    " counted), split into drops and rises.",
    sql=f"""
with history as (
  select
    p.listing_id,
    p.observed_at,
    p.price_czk,
    lag(p.price_czk) over (partition by p.listing_id order by p.observed_at) as previous_price,
    row_number() over (partition by p.listing_id order by p.observed_at)    as n
  from listing_price p
)
select
  (h.observed_at at time zone 'Europe/Prague')::date as "Day",
  case when h.price_czk < h.previous_price then 'drop'
       when h.price_czk > h.previous_price then 'rise'
       else 'on request / other' end                 as "Change",
  count(*)                                           as "Changes"
from history h
join listing l on l.id = h.listing_id
where h.n > 1
  [[and l.property_type = upper({{{{property_type}}}})]]
group by 1, 2
order by 1, 2
""",
    tags=(TYPE_TAG,),
    viz={"graph.dimensions": ["Day", "Change"], "graph.metrics": ["Changes"],
         "stackable.stack_type": "stacked"},
)

NOTE = Text("""\
## Price drops
A listing gets a new price point each time a crawl sees its price change. A drop is a current \
asking price below the **first** price the tracker saw. **This page is empty at first**: it \
fills as the crawls repeat (every 4 hours when the schedule is on) and sellers cut prices. \
Back to [Explore listings](<<Explore listings>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Listings whose asking price fell since the tracker first saw them.",
    filters=[
        Filter("property_type", "Property type", "property_type", values=PROPERTY_TYPES),
    ],
    layout=rows(
        [(NOTE, 16, 4), (COUNT, 8, 4)],
        [(DROPS, 24, 12)],
        [(CHANGES_PER_DAY, 24, 6)],
    ),
)
