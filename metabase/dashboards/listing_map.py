"""Map: listings that have GPS coordinates (v_rpt_listing_points, R__50)."""

from spec import (
    PROPERTY_TYPES,
    Card,
    Dashboard,
    Filter,
    Tag,
    Text,
    m2_order,
    m2_price,
    rows,
    table_viz,
)

NAME = "Map"

TAGS = (
    Tag("property_type", "Property type", "dimension",
        field=("v_rpt_listing_points", "property_type")),
    Tag("status", "Status", "dimension", field=("v_rpt_listing_points", "status")),
    Tag("max_price", "Max price (CZK)", "number"),
)

WHERE = """
where {{property_type}}
  and {{status}}
  [[and (price_czk <= {{max_price}} or price_czk is null)]]
"""

PINS = Card(
    name="Map: listing pins",
    display="map",
    description="One pin per listing with GPS coordinates; click a pin for its details.",
    sql=f"""
select
  lat,
  lon,
  title                as "Title",
  property_type        as "Type",
  price_czk            as "Price (CZK)",
  {m2_price()}
                       as "CZK/m²",
  disposition          as "Disposition",
  locality_text        as "Locality",
  status               as "Status",
  url
from v_rpt_listing_points
{WHERE}
""",
    tags=TAGS,
    viz={
        "map.type": "pin",
        "map.pin_type": "markers",
        "map.latitude_column": "lat",
        "map.longitude_column": "lon",
    },
)

POINTS = Card(
    name="Map: listings on the map",
    description="The listings shown on the map, cheapest per m² first (of usable area; plots"
    " per m² of plot area, after flats and houses).",
    sql=f"""
select
  title                                               as "Title",
  property_type                                       as "Type",
  status                                              as "Status",
  price_czk                                           as "Price (CZK)",
  {m2_price()}
                                                      as "CZK/m²",
  usable_area_m2                                      as "Usable m²",
  land_area_m2                                        as "Land m²",
  disposition                                         as "Disposition",
  locality_text                                       as "Locality",
  round(lat::numeric, 5)                              as "Lat",
  round(lon::numeric, 5)                              as "Lon",
  url
from v_rpt_listing_points
{WHERE}
order by {m2_order()}, listing_id
""",
    tags=TAGS,
    viz=table_viz(),
)

COVERAGE = Card(
    name="Map: GPS coverage",
    description="Listings per type and how many have GPS coordinates yet.",
    sql="""
select
  property_type                                        as "Type",
  count(*)                                             as "Listings",
  count(lat)                                           as "With GPS",
  count(lat)::numeric / nullif(count(*), 0)            as "Share"
from v_rpt_listings
where status in ('ACTIVE', 'MISSING')
group by property_type
order by property_type
""",
    viz=table_viz(links=(), columns={"Share": {"number_style": "percent", "decimals": 1}}),
)

NOTE = Text("""\
## Map
Only listings with GPS coordinates appear here. Coordinates come from the listing's detail \
page, which the tracker fetches a few hundred at a time per crawl, so **the map fills in as \
detail pages are fetched**. Pins use OpenStreetMap tiles. Back to \
[Explore listings](<<Explore listings>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Pin map of listings with GPS coordinates.",
    filters=[
        Filter("property_type", "Property type", "property_type", values=PROPERTY_TYPES,
               multi=True),
        Filter("status", "Status", "status",
               values=("ACTIVE", "MISSING", "REMOVED", "SOLD_CONFIRMED"), multi=True),
        Filter("max_price", "Max price (CZK)", "max_price", type="number/="),
    ],
    layout=rows(
        [(NOTE, 15, 4), (COVERAGE, 9, 4)],
        [(PINS, 24, 14)],
        [(POINTS, 24, 9)],
    ),
)
