"""Explore listings: every active listing with the filters a buyer needs. Opened first."""

import os

from spec import (
    ENERGY_CLASSES,
    FEATURE_COLUMNS,
    HEATING_VALUES,
    PROPERTY_TYPES,
    WEB_BASE_URL,
    YES_NO_UNKNOWN,
    Card,
    Dashboard,
    Filter,
    Stack,
    Tag,
    Text,
    column_key,
    kind,
    m2_order,
    m2_price,
    plot_price_per_m2,
    rows,
    search_clause,
    table_viz,
    usable_price_per_m2,
)

NAME = "Explore listings"

# Default of the "Max price" filter: INTEREST_FLAT_MAX_PRICE_CZK when the provisioner has it set.
_raw = os.environ.get("INTEREST_FLAT_MAX_PRICE_CZK", "").strip()
MAX_PRICE_DEFAULT = int(_raw) if _raw.isdigit() and int(_raw) > 0 else None

DISPOSITIONS = (
    "1+kk", "1+1", "2+kk", "2+1", "3+kk", "3+1", "4+kk", "4+1",
    "5+kk", "5+1", "6+kk", "6+1", "atyp", "garsoniera",
)

TAGS = (
    Tag("property_type", "Property type", "dimension", field=("v_rpt_listings", "property_type")),
    Tag("disposition", "Disposition", "dimension", field=("v_rpt_listings", "disposition")),
    Tag("max_price", "Max price (CZK)", "number", default=MAX_PRICE_DEFAULT),
    Tag("min_price", "Min price (CZK)", "number"),
    Tag("place", "City or locality", "text"),
    Tag("top_floor", "Top floor (flats)", "text"),
    Tag("price_on_request", "Price on request", "text"),
    Tag("heating", "Heating", "text"),
    Tag("insulation", "Insulation", "text"),
    Tag("reconstructed", "Reconstructed", "text"),
    Tag("energy_class", "Energy class", "dimension", field=("v_rpt_listings", "energy_class")),
)

# Max/min price keep listings without a price (on request or never seen), like the interest
# filter does; "Price on request = no" hides them. Top floor filters flats only: other types pass.
# Heating is a multi-select variable (Metabase expands it to 'A', 'B'): any of the chosen kinds.
# No square brackets inside [[ ]]: Metabase ends the optional clause at the first "]]".
# Insulation and Reconstructed treat "not read yet" (null) as UNKNOWN.
WHERE = f"""
where status = 'ACTIVE'
  and {{{{property_type}}}}
  and {{{{disposition}}}}
  and {{{{energy_class}}}}
  [[and (price_czk <= {{{{max_price}}}} or price_czk is null)]]
  [[and (price_czk >= {{{{min_price}}}} or price_czk is null)]]
  {search_clause("search_text", "place")}
  [[and (property_type <> 'FLAT' or coalesce(top_floor, 'UNKNOWN') = upper({{{{top_floor}}}}))]]
  [[and price_on_request = (lower({{{{price_on_request}}}}) = 'yes')]]
  [[and exists (select 1 from unnest(heating) h where h in ({{{{heating}}}}))]]
  [[and coalesce(insulation, 'UNKNOWN') = upper({{{{insulation}}}})]]
  [[and coalesce(reconstructed, 'UNKNOWN') = upper({{{{reconstructed}}}})]]
"""

LISTINGS = Card(
    name="Explore: active listings",
    description="Active listings matching the filters, cheapest per m² first (flats and houses"
    " per m² of usable area, then plots per m² of plot area). Kind: building plot / other /"
    " unknown for plots, the site's own subtype for houses. The table shows at most 2,000 rows;"
    " the count card shows the full number.",
    sql=f"""
select
  title                                                     as "Title",
  property_type                                             as "Type",
  {kind()}
                                                            as "Kind",
  price_czk                                                 as "Price (CZK)",
  {m2_price()}
                                                            as "CZK/m²",
  usable_area_m2                                            as "Usable m²",
  land_area_m2                                              as "Land m²",
  disposition                                               as "Disposition",
  url,
  floor_text                                                as "Floor (NP/total)",
  case when property_type = 'FLAT' then coalesce(top_floor, 'UNKNOWN') end
                                                            as "Top floor",
{FEATURE_COLUMNS},
  locality_text                                             as "Locality",
  (first_seen_at at time zone 'Europe/Prague')::date        as "First seen",
  days_listed                                               as "Days listed"
from v_rpt_listings
{WHERE}
order by {m2_order()}, price_czk asc nulls last, listing_id
""",
    tags=TAGS,
    viz=table_viz(),
)

COUNTS = Card(
    name="Explore: matching listings by type",
    description="How many active listings match the filters, with median prices (CZK/m² of"
    " usable area; for plots of plot area, and the All row leaves plots out of it). Map pins: the"
    " properties among them with GPS coordinates, one pin each on the map (at most 2,000 shown).",
    sql=f"""
select
  coalesce(property_type, 'All')                                         as "Type",
  count(*)                                                               as "Listings",
  count(price_czk)                                                       as "With price",
  count(*) filter (where price_on_request)                               as "On request",
  round(percentile_cont(0.5) within group (order by price_czk))::bigint  as "Median price (CZK)",
  round(case when grouping(property_type) = 1
             then percentile_cont(0.5) within group (order by {usable_price_per_m2()})
             else percentile_cont(0.5) within group (order by {m2_price()}) end)::bigint
                                                                         as "Median CZK/m²",
  count(distinct coalesce(property_id, -listing_id)) filter (where lat is not null)
                                                                         as "Map pins"
from v_rpt_listings
{WHERE}
group by rollup (property_type)
order by grouping(property_type), property_type
""",
    tags=TAGS,
    viz=table_viz(links=()),
)

# One pin per property (a listing without a property is its own pin): of its listings that match
# the filters and have GPS, the cheapest per m² (the table's order) gives the pin and its details;
# "Sites" lists every site with a matching listing of the property. The filters are the table's
# (same tags, same WHERE). Metabase answers a dashboard card with at most 2,000 rows, so the pins
# come cheapest per m² first and the count card's "Map pins" tells when the map is cut off.
# The pin tooltip lists every column under its own name, hence few columns, as ready text.
# Clicking a pin opens the property in the web UI (click behavior, filled from the clicked row).
MAP = Card(
    name="Explore: map",
    display="map",
    description="One pin per property among the matching listings that have GPS coordinates (its"
    " cheapest listing per m²); hover a pin for its details, click it to open the property in the"
    " web UI. At most 2,000 pins, cheapest per m² first: when the count card's Map pins is above"
    " 2,000, narrow the filters (type, price, place) to see all.",
    sql=f"""
with matching as (
  select listing_id, coalesce(property_id, -listing_id) as pin_key, property_id, source, url,
         title, price_czk, price_on_request, usable_area_m2, land_area_m2, locality_text,
         lat, lon, property_type, property_subtype,
         {usable_price_per_m2()} as usable_price_per_m2,
         {plot_price_per_m2()} as plot_price_per_m2
  from v_rpt_listings
{WHERE.strip()}
),
sites as (
  select pin_key, string_agg(distinct source, ', ' order by source) as sources
  from matching
  group by pin_key
),
pins as (
  select distinct on (pin_key) *
  from matching
  where lat is not null and lon is not null
  order by pin_key, usable_price_per_m2 asc nulls last, plot_price_per_m2 asc nulls last,
           price_czk asc nulls last, listing_id
)
select
  p.lat,
  p.lon,
  p.title                                                   as "Title",
  case when p.price_czk is not null
       then replace(to_char(p.price_czk, 'FM999,999,999,990'), ',', ' ') || ' CZK'
       when p.price_on_request then 'on request'
  end                                                       as "Price",
  replace(to_char(coalesce(p.usable_price_per_m2, p.plot_price_per_m2), 'FM999,999,990'),
          ',', ' ')
                                                            as "CZK/m²",
  nullif(concat_ws(', ', trim_scale(p.usable_area_m2) || ' m²',
                   'land ' || trim_scale(p.land_area_m2) || ' m²',
                   case when p.property_type = 'LAND' then {kind("p")} end), '')
                                                            as "Area",
  p.locality_text                                           as "Locality",
  s.sources                                                 as "Sites",
  p.property_id                                             as "Property",
  p.url
from pins p
join sites s using (pin_key)
order by p.usable_price_per_m2 asc nulls last, p.plot_price_per_m2 asc nulls last,
         p.price_czk asc nulls last, p.listing_id
""",
    tags=TAGS,
    viz={
        "map.type": "pin",
        "map.pin_type": "markers",
        "map.latitude_column": "lat",
        "map.longitude_column": "lon",
        # The tooltip formats the values with these settings (it ignores column titles).
        "column_settings": {
            column_key("lat"): {"decimals": 5},
            column_key("lon"): {"decimals": 5},
            column_key("Property"): {"prefix": "#", "number_separators": "."},
        },
        "click_behavior": {
            "type": "link",
            "linkType": "url",
            "linkTemplate": WEB_BASE_URL + "/property/{{Property}}",
        },
    },
)

START_HERE = Text("""\
## Start here
Asking prices of flats, houses and plots (type LAND) for sale in the Moravian-Silesian region, \
as crawled from the listing portals (idnes, bezrealitky, RE/MAX and bazos). They are asking \
prices, not sale prices.

- [Explore listings](<<Explore listings>>): this page. Active listings with filters, on a map \
and in a table, cheapest per m² first.
- [Market overview](<<Market overview>>): counts, median price and CZK/m² by district and \
disposition, building plots by district, new listings per day.
- [Price drops](<<Price drops>>): listings that got cheaper since the tracker first saw them.
- [Removed / probably sold](<<Removed / probably sold>>): listings that left the market, at \
their last asking price.
- [Map](<<Map>>): listings with GPS coordinates.
- [Crawl health](<<Crawl health>>): did the crawls run and see the whole site?
- [My interest](<<My interest>>) and [Watchlist](<<Watchlist>>): your interest filter \
(`INTEREST_*` in .env) and the listings you watch.
- [Properties (deduplicated)](<<Properties (deduplicated)>>): one row per flat, house or plot \
across sites. [Cross-site duplicates](<<Cross-site duplicates>>), [Relists](<<Relists>>) and \
[Sold calibration](<<Sold calibration>>) check the matching and the "probably sold" guess.

**Filters:** max and min price keep listings with the price on request; set *Price on request* \
to `no` to hide them. *Top floor* (YES, NO, UNKNOWN) applies to flats only; houses and plots \
pass through. *Disposition* applies to every type, and idnes houses usually have no disposition \
(plots never), so filtering by disposition hides them. *City or locality* ignores case and \
accents. *Days listed* counts from the portal's own listing date when it is known. Click \
*open ↗* to see the listing. The table shows at most 2,000 rows.

**Plots** (type LAND): *Land m²* is the plot area and *CZK/m²* is per m² of plot area (per m² of \
usable area for flats and houses, which the table lists first). *Kind*: building plot (the \
listing says so), unknown (it does not say) or other (its text names another kind: field, \
meadow, forest, garden ...). Few plots have GPS coordinates, so most are not on the map.

**Map:** one pin per property among the matching listings that have GPS coordinates (most bazos \
listings have none), placed and described by its cheapest listing per m². Hover a pin for its \
details; click it to open the property in the [web UI](%WEB_BASE_URL%/). The map follows the \
filters like the table. It shows at most 2,000 pins, cheapest per m² first: when *Map pins* in \
the count card is higher, narrow the filters (type, price, place) to see them all.

**Building features** (heating, insulation, reconstruction, condition, energy class) come from \
the listing page. A blank cell means that page has not been read yet; the *Insulation* and \
*Reconstructed* filters count it as UNKNOWN. *Heating* matches any of the chosen kinds; \
*central* is central heating whose fuel the listing does not name.
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Active listings (flats, houses, plots) with filters for type, price,"
    " disposition, place, floor and building features.",
    filters=[
        Filter("property_type", "Property type", "property_type", values=PROPERTY_TYPES,
               multi=True),
        Filter("max_price", "Max price (CZK)", "max_price", type="number/=",
               default=[MAX_PRICE_DEFAULT] if MAX_PRICE_DEFAULT else None),
        Filter("min_price", "Min price (CZK)", "min_price", type="number/="),
        Filter("disposition", "Disposition", "disposition", values=DISPOSITIONS, multi=True),
        Filter("place", "City or locality", "place"),
        Filter("top_floor", "Top floor (flats)", "top_floor", values=YES_NO_UNKNOWN),
        Filter("price_on_request", "Price on request", "price_on_request", values=("yes", "no")),
        Filter("heating", "Heating", "heating", values=HEATING_VALUES, multi=True),
        Filter("insulation", "Insulation", "insulation", values=YES_NO_UNKNOWN),
        Filter("reconstructed", "Reconstructed", "reconstructed", values=YES_NO_UNKNOWN),
        Filter("energy_class", "Energy class", "energy_class", values=ENERGY_CLASSES, multi=True),
    ],
    layout=rows(
        [(START_HERE, 9, 23), Stack(15, ((COUNTS, 6), (MAP, 17)))],
        [(LISTINGS, 24, 18)],
    ),
)
