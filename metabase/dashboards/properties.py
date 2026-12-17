"""Properties (deduplicated): one row per flat, house or plot, however many listings show it.

Reads v_property and v_interest_properties (R__60, owner P2-A; columns frozen in docs/PHASE2.md)
and listing.property_id for the listing links. A property links to its page in the web UI
(WEB_BASE_URL/property/<id>).
"""

from spec import (
    PROPERTY_TYPES,
    SOURCES,
    WEB_BASE_URL,
    Card,
    Dashboard,
    Filter,
    Tag,
    Text,
    bar_viz,
    plot_price_per_m2,
    property_link,
    rows,
    table_viz,
)

NAME = "Properties (deduplicated)"

# Best price per m² of a property (aliased p): of usable area for flats and houses, of plot area
# for plots; the order terms list flats and houses before plots (never interleaved).
BEST_USABLE_M2 = ("case when p.best_price_czk is not null and p.usable_area_m2 > 0"
                  " then round(p.best_price_czk / p.usable_area_m2) end")
BEST_PLOT_M2 = plot_price_per_m2("p", "best_price_czk")

TYPE_TAG = Tag("property_type", "Property type", "text")
SCOPE_TAG = Tag("scope", "Show", "text")
# Bargain cards only: red-flag properties (share sale, demolition, auction, lifelong tenancy,
# easement, rental) are hidden unless the filter says "show".
FLAGGED_TAG = Tag("flagged", "Red flags", "text", default="hide")
SOURCE_TAG = Tag("source", "Source", "text")
SITES_TAG = Tag("sites", "Listed on", "text")
# For a property view aliased p. Source is a multi-select variable (Metabase expands it to
# 'a', 'b'). No square brackets inside [[ ]]: Metabase ends the optional clause at the first "]]".
TYPE_P = "[[and p.property_type = upper({{property_type}})]]"
SOURCE_P = "[[and exists (select 1 from unnest(p.sources) s where s in ({{source}}))]]"
SITES_P = "[[and (cardinality(p.sources) > 1) = (lower({{sites}}) = 'several sites')]]"
# For v_bargain aliased p: "my interest" keeps the interest set, "all" every bargain.
SCOPE_P = "[[and (p.in_interest or lower({{scope}}) = 'all')]]"
FLAGGED_P = "and (not p.flagged or lower({{flagged}}) = 'show')"

# One link per source and property: its active listing on that site if any, else the one seen
# last. A CTE named links; join it as k.
LINKS_CTE = "links as (\n  select\n    l.property_id,\n" + ",\n".join(
    f"    (array_agg(l.url order by l.status in ('ACTIVE', 'MISSING') desc, l.last_seen_at desc,"
    f" l.id) filter (where l.source = '{s}'))[1] as {s}"
    for s in SOURCES
) + "\n  from listing l\n  where l.property_id is not null\n  group by l.property_id\n)"
LINK_COLUMNS = ", ".join(f"k.{s}" for s in SOURCES)
LINK_SETTINGS = {"remax": {"column_title": "RE/MAX"}}

# Merged building features of a property (v_property has no condition column).
PROPERTY_FEATURES = """\
  case when p.property_type = 'FLAT' then coalesce(p.top_floor, 'UNKNOWN') end
                                                                as "Top floor",
  lower(replace(array_to_string(p.heating, ', '), '_', ' '))    as "Heating",
  p.insulation                                                  as "Insulation",
  case when p.reconstructed = 'YES' and p.reconstruction_year is not null
       then 'YES ' || p.reconstruction_year else p.reconstructed end
                                                                as "Reconstructed",
  p.energy_class                                                as "Energy class\""""


def property_table_viz(extra: dict | None = None) -> dict:
    columns = {**property_link(), **LINK_SETTINGS, **(extra or {})}
    return table_viz(links=SOURCES, columns=columns)


ACTIVE = Card(
    name="Properties: active",
    requires="v_property",
    display="scalar",
    description="Properties with at least one active (or missing) listing.",
    sql="select count(*) as \"Active properties\" from v_property p"
    f" where status = 'ACTIVE' {TYPE_P}",
    tags=(TYPE_TAG,),
)

MULTI_SITE = Card(
    name="Properties: active on 2+ sites",
    requires="v_property",
    display="scalar",
    description="Active properties whose listings come from two or more sites.",
    sql="select count(*) as \"On 2+ sites\" from v_property p"
    f" where status = 'ACTIVE' and cardinality(p.sources) > 1 {TYPE_P}",
    tags=(TYPE_TAG,),
)

INTEREST_PROPERTIES = Card(
    name="Properties: in the interest set",
    requires="v_interest_properties",
    display="scalar",
    description="Properties whose merged values match the interest filter (v_interest_properties).",
    sql="select count(*) as \"Interest properties\" from v_interest_properties p"
    f" where true {TYPE_P}",
    tags=(TYPE_TAG,),
)

INTEREST_LISTINGS = Card(
    name="Properties: interest listings (for comparison)",
    display="scalar",
    description="Listings matching the interest filter one by one (v_interest_listings): the count"
    " before deduplication.",
    sql="select count(*) as \"Interest listings\" from v_interest_listings"
    " where true [[and property_type = upper({{property_type}})]]",
    tags=(TYPE_TAG,),
)

INTEREST_VS_LISTINGS = Card(
    name="Properties: interest set, properties vs listings",
    requires="v_interest_properties",
    description="One property = one or more listings. Interest listings: listings that match the"
    " interest filter one by one. Interest properties: properties whose merged values match it"
    " (best price). Their active listings: every active listing of those properties, on any site"
    " and at any price.",
    sql=f"""
with l as (
  select coalesce(property_type, 'All') as t, count(*) as n
  from v_interest_listings
  where true [[and property_type = upper({{{{property_type}}}})]]
  group by rollup (property_type)
),
p as (
  select
    coalesce(p.property_type, 'All')                     as t,
    count(*)                                             as n,
    count(*) filter (where cardinality(p.sources) > 1)   as multi,
    sum(p.active_listing_count)                          as listings
  from v_interest_properties p
  where true {TYPE_P}
  group by rollup (p.property_type)
)
select
  p.t                                                    as "Type",
  l.n                                                    as "Interest listings",
  p.n                                                    as "Interest properties",
  p.listings                                             as "Their active listings",
  round(p.listings::numeric / nullif(p.n, 0), 2)         as "Listings per property",
  p.multi                                                as "On 2+ sites",
  p.n - p.multi                                          as "On one site"
from p
left join l on l.t = p.t
order by p.t = 'All', p.t
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

BY_TYPE_STATUS = Card(
    name="Properties: by type and status",
    requires="v_property",
    description="Every property (all prices). ACTIVE: a listing is still online; SOLD_CONFIRMED:"
    " RE/MAX said sold and no listing is online; REMOVED: every listing is gone and none is"
    " sold-confirmed (probably sold). Listings: all listings of these properties. Relisted is"
    " information only.",
    sql=f"""
select
  case when grouping(p.property_type) = 1 then 'All' else p.property_type end as "Type",
  case when grouping(p.status) = 1 then 'All' else p.status end               as "Status",
  count(*)                                                                    as "Properties",
  sum(p.listing_count)                                                        as "Listings",
  count(*) filter (where cardinality(p.sources) > 1)                          as "On 2+ sites",
  count(*) filter (where p.relisted)                                          as "Relisted (info)"
from v_property p
where true {TYPE_P}
group by grouping sets ((p.property_type, p.status), (p.property_type), ())
order by grouping(p.property_type), p.property_type, grouping(p.status), p.status
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

BY_DISTRICT = Card(
    name="Properties: by district",
    requires="v_property",
    description="Properties per okres: active ones by type, those in the interest set, those that"
    " left the market (probably sold = every listing gone, none sold-confirmed; sold) and active"
    " ones that are gone from one site but still listed on another.",
    sql=f"""
select
  coalesce(p.district, '(unknown)')                                         as "District",
  count(*) filter (where p.status = 'ACTIVE' and p.property_type = 'FLAT')  as "Active flats",
  count(*) filter (where p.status = 'ACTIVE' and p.property_type = 'HOUSE') as "Active houses",
  count(*) filter (where p.status = 'ACTIVE' and p.property_type = 'LAND')  as "Active plots",
  (select count(*) from v_interest_properties i
    where i.district is not distinct from p.district
    [[and i.property_type = upper({{{{property_type}}}})]])                 as "In the interest set",
  sum(p.active_listing_count) filter (where p.status = 'ACTIVE')            as "Active listings",
  count(*) filter (where p.status = 'REMOVED')                              as "Probably sold",
  count(*) filter (where p.status = 'SOLD_CONFIRMED')                       as "Sold (confirmed)",
  count(*) filter (where p.status = 'ACTIVE' and exists (
    select 1 from listing l
    where l.property_id = p.property_id and l.status in ('REMOVED', 'SOLD_CONFIRMED')))
                                                                            as "Gone from a site, still listed"
from v_property p
where true {TYPE_P}
group by p.district
order by count(*) filter (where p.status = 'ACTIVE') desc, 1
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

BY_DISTRICT_CHART = Card(
    name="Properties: active by district",
    requires="v_property",
    display="bar",
    sql=f"""
select
  coalesce(p.district, '(unknown)')  as "District",
  p.property_type                    as "Type",
  count(*)                           as "Active properties"
from v_property p
where p.status = 'ACTIVE' {TYPE_P}
group by 1, 2
order by 1, 2
""",
    tags=(TYPE_TAG,),
    viz=bar_viz(["District", "Type"], ["Active properties"], stacked=True),
)

INTEREST_TABLE = Card(
    name="Properties: interest properties",
    requires="v_interest_properties",
    description="Properties in the interest set, cheapest per m² first (flats and houses per m²"
    " of usable area, then plots per m² of plot area): merged values over all their listings, the"
    " best (lowest) and highest active asking price, and a link to each site's listing. Property"
    " opens the web UI's page with every listing and the price history. The table shows at most"
    " 2,000 rows; filter by type to see all.",
    sql=f"""
with {LINKS_CTE}
select
  p.property_id,
  p.property_type                                               as "Type",
  p.disposition                                                 as "Disposition",
  p.usable_area_m2                                              as "Usable m²",
  p.land_area_m2                                                as "Land m²",
  p.best_price_czk                                              as "Best price (CZK)",
  p.max_price_czk                                               as "Max price (CZK)",
  p.price_on_request                                            as "On request",
  coalesce({BEST_USABLE_M2}, {BEST_PLOT_M2})
                                                                as "CZK/m² (best)",
  p.city                                                        as "City",
  p.district                                                    as "District",
  array_to_string(p.sources, ', ')                              as "Sites",
  p.listing_count                                               as "Listings",
{PROPERTY_FEATURES},
  (p.first_seen_at at time zone 'Europe/Prague')::date          as "First seen",
  (p.last_seen_at at time zone 'Europe/Prague')::date           as "Last seen",
  p.match_confidence                                            as "Match confidence",
  {LINK_COLUMNS}
from v_interest_properties p
join links k on k.property_id = p.property_id
where true {TYPE_P} {SOURCE_P} {SITES_P}
order by {BEST_USABLE_M2} asc nulls last, {BEST_PLOT_M2} asc nulls last,
         p.best_price_czk asc nulls last, p.property_id
""",
    tags=(TYPE_TAG, SOURCE_TAG, SITES_TAG),
    viz=property_table_viz(),
)

PRICE_SPREAD = Card(
    name="Properties: same property, different prices",
    requires="v_interest_properties",
    description="Interest properties with two or more active listings whose asking prices differ,"
    " largest difference first: the same flat, house or plot is cheaper on one site.",
    sql=f"""
with {LINKS_CTE}
select
  p.property_id,
  p.property_type                                                          as "Type",
  p.disposition                                                            as "Disposition",
  p.usable_area_m2                                                         as "Usable m²",
  p.city                                                                   as "City",
  array_to_string(p.sources, ', ')                                         as "Sites",
  p.active_listing_count                                                   as "Active listings",
  p.best_price_czk                                                         as "Best price (CZK)",
  p.max_price_czk                                                          as "Max price (CZK)",
  p.max_price_czk - p.best_price_czk                                       as "Difference (CZK)",
  round(100.0 * (p.max_price_czk - p.best_price_czk) / p.best_price_czk, 1) as "Difference %",
  p.match_confidence                                                       as "Match confidence",
  {LINK_COLUMNS}
from v_interest_properties p
join links k on k.property_id = p.property_id
where p.active_listing_count > 1 and p.max_price_czk > p.best_price_czk
  {TYPE_P} {SOURCE_P} {SITES_P}
order by 11 desc, p.property_id
""",
    tags=(TYPE_TAG, SOURCE_TAG, SITES_TAG),
    viz=property_table_viz(),
)

BARGAIN_COUNT = Card(
    name="Bargains: properties",
    requires="v_bargain",
    display="scalar",
    description="Active properties priced well below comparables (median price per m²) or cut from"
    " their peak price (v_bargain, thresholds BARGAIN_* in .env). Red-flag properties are hidden"
    " unless the Red flags filter says show.",
    sql="select count(*) as \"Bargains\" from v_bargain p"
    f" where true {TYPE_P} {SCOPE_P} {FLAGGED_P}",
    tags=(TYPE_TAG, SCOPE_TAG, FLAGGED_TAG),
)

BARGAINS = Card(
    name="Bargains: properties below the median or cut",
    requires="v_bargain",
    description="Properties whose price per m² is at least 15 % (default; BARGAIN_BELOW_MEDIAN_PCT)"
    " below the median of comparable active properties (same type and town, flats the same"
    " disposition, cottages only with cottages; the district when the town has fewer than 5"
    " comparables, BARGAIN_MIN_COMPARABLES; houses below BARGAIN_HOUSE_MIN_PRICE_CZK are left out;"
    " plots that say they are building plots, Compared as LAND, per m² of plot area with plots of"
    " a similar size), or whose asking price is at least 5 % (BARGAIN_PRICE_DROP_PCT) below the"
    " highest price it ever asked. Biggest discount first. Properties with a red flag (share sale, demolition, auction,"
    " lifelong tenancy, easement, rental; found in the listing text) are hidden unless the Red"
    " flags filter says show."
    " The table shows at most 2,000 rows; the web UI's Bargains page lists them all.",
    sql=f"""
with {LINKS_CTE}
select
  p.property_id,
  p.property_type                                               as "Type",
  p.disposition                                                 as "Disposition",
  p.usable_area_m2                                              as "Usable m²",
  v.land_area_m2                                                as "Land m²",
  p.price_czk                                                   as "Price (CZK)",
  p.price_per_m2                                                as "CZK/m²",
  case when p.below_median then p.median_price_per_m2 end       as "Median CZK/m²",
  case when p.below_median then p.discount_pct end              as "Below median %",
  case when p.below_median then p.comparable_count end          as "Comparables",
  case when p.below_median then p.comparable_scope end          as "Compared within",
  case when p.price_drop then p.peak_price_czk end              as "Peak price (CZK)",
  case when p.price_drop then p.drop_pct end                    as "Price cut %",
  case when p.price_drop
       then (p.drop_since at time zone 'Europe/Prague')::date end as "Cut since",
  p.bargain_kind                                                as "Kind",
  p.in_interest                                                 as "In interest set",
  p.comparable_class                                            as "Compared as",
  array_to_string(p.flags, ', ')                                as "Red flags",
  p.renovation                                                  as "Renovation",
  p.city                                                        as "City",
  p.district                                                    as "District",
  {LINK_COLUMNS}
from v_bargain p
join links k on k.property_id = p.property_id
left join v_property v on v.property_id = p.property_id
where true {TYPE_P} {SCOPE_P} {FLAGGED_P}
order by p.bargain_score desc, p.property_id
limit 2000
""",
    tags=(TYPE_TAG, SCOPE_TAG, FLAGGED_TAG),
    viz=property_table_viz(),
)

NOTE = Text(f"""\
## Properties, not listings
A **property** is one flat, house or plot. The tracker groups the listings that show it (on several \
sites, or re-posted) by agency reference, location, area, disposition and price; see \
[Cross-site duplicates](<<Cross-site duplicates>>) for how, and how sure. Counts here count \
properties once. **Best price** is the lowest active asking price of a property, **max** the \
highest. Merged values (area, disposition, features) come from its best listing: active first, \
exact location, detail page read, most recently seen.

*Property* opens the property in the [web UI]({WEB_BASE_URL}/) with every listing, the merged \
price history and a map; *idnes*, *bezrealitky*, *RE/MAX* and *bazos* open that site's listing. \
**Filters:** *Property type* applies to every card; *Source* and *Listed on* (one site / several \
sites) to the two property tables; *Show* (my interest / all) and *Red flags* (hide / show; share sale, demolition, auction, lifelong tenancy, easement, rental) to the bargain cards. **Bargains** \
are active properties far below the median price per m² of their comparables, or cut from their \
peak price (see the web UI's Bargains page). Back to [Explore listings](<<Explore listings>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="One row per flat, house or plot across sites and re-posts: counts by type,"
    " district and status, and the interest properties with links to every listing.",
    filters=[
        Filter("property_type", "Property type", "property_type", values=PROPERTY_TYPES),
        Filter("source", "Source", "source", values=SOURCES, multi=True),
        Filter("sites", "Listed on", "sites", values=("one site", "several sites")),
        Filter("scope", "Show", "scope", values=("my interest", "all"), default=["my interest"]),
        Filter("flagged", "Red flags", "flagged", values=("hide", "show"), default=["hide"]),
    ],
    layout=rows(
        [(ACTIVE, 6, 3), (MULTI_SITE, 6, 3), (INTEREST_PROPERTIES, 6, 3),
         (INTEREST_LISTINGS, 6, 3)],
        [(NOTE, 12, 7), (INTEREST_VS_LISTINGS, 12, 7)],
        [(BY_TYPE_STATUS, 10, 8), (BY_DISTRICT, 14, 8)],
        [(INTEREST_TABLE, 24, 16)],
        [(PRICE_SPREAD, 24, 9)],
        [(BARGAIN_COUNT, 6, 3)],
        [(BARGAINS, 24, 12)],
        [(BY_DISTRICT_CHART, 24, 7)],
    ),
)
