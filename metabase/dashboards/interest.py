"""My interest: listings matching the interest filter (v_interest_listings, owner IW).

The cards use the frozen columns of docs/CONTRACTS.md section 5.2. Until the view exists they are
skipped as pending-view; re-run provision.py once it does.
"""

from spec import (
    FEATURE_COLUMNS,
    PROPERTY_TYPES,
    Card,
    Dashboard,
    Filter,
    Tag,
    Text,
    building_plot,
    kind,
    m2_order,
    m2_price,
    plot_price_per_m2,
    rows,
    table_viz,
    usable_price_per_m2,
)

NAME = "My interest"
VIEW = "v_interest_listings"

TYPE_TAG = Tag("property_type", "Property type", "text")
TYPE_CLAUSE = "[[and property_type = upper({{property_type}})]]"

PROFILE = Card(
    name="My interest: current profile",
    description="The interest filter as the app last wrote it from .env (INTEREST_* keys).",
    sql="""
select
  property_type                                                           as "Type",
  max_price_czk                                                           as "Max price (CZK)",
  min_area_m2                                                             as "Min usable m²",
  min_land_m2                                                             as "Min land m²",
  case when cardinality(dispositions) = 0 then 'any'
       else array_to_string(dispositions, ', ') end                       as "Dispositions",
  case when cardinality(districts) = 0 then 'all of MSK'
       else array_to_string(districts, ', ') end                          as "Districts",
  case when property_type <> 'FLAT' then null
       when not top_floor_only then 'any floor'
       when include_unknown_floor then 'top floor or unknown'
       else 'top floor only' end                                          as "Floor"
from interest_profile
order by property_type
""",
    viz=table_viz(links=()),
)

BY_TYPE = Card(
    name="My interest: matching listings by type",
    requires=VIEW,
    description="CZK/m² of usable area; for plots of plot area (the All row leaves plots out).",
    sql=f"""
select
  coalesce(property_type, 'All')                                          as "Type",
  count(*)                                                                as "Listings",
  count(price_czk)                                                        as "With price",
  count(*) filter (where 'PRICE_ON_REQUEST' = any(flags))                 as "On request",
  count(*) filter (where 'FLOOR_UNKNOWN' = any(flags))                    as "Floor unknown",
  count(*) filter (where 'PRICE_DROP' = any(flags))                       as "Price drop",
  round(percentile_cont(0.5) within group (order by price_czk))::bigint   as "Median price (CZK)",
  round(case when grouping(property_type) = 1
             then percentile_cont(0.5) within group (order by {usable_price_per_m2()})
             else percentile_cont(0.5) within group (order by {m2_price()}) end)::bigint
                                                                          as "Median CZK/m²"
from {VIEW}
where true {TYPE_CLAUSE}
group by rollup (property_type)
order by grouping(property_type), property_type
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

PROPERTIES_BY_TYPE = Card(
    name="My interest: matching properties by type",
    requires="v_interest_properties",
    description="The same filter counted per property (one flat or house, however many listings"
    " show it; v_interest_properties): see the Properties (deduplicated) dashboard.",
    sql=f"""
select
  coalesce(property_type, 'All')                                          as "Type",
  count(*)                                                                as "Properties",
  count(*) filter (where cardinality(sources) > 1)                        as "On 2+ sites",
  sum(active_listing_count)                                               as "Active listings",
  count(*) filter (where price_on_request)                                as "On request",
  round(percentile_cont(0.5) within group (order by best_price_czk))::bigint
                                                                          as "Median best price (CZK)"
from v_interest_properties
where true {TYPE_CLAUSE}
group by rollup (property_type)
order by grouping(property_type), property_type
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

LISTINGS = Card(
    name="My interest: listings",
    requires=VIEW,
    description="Listings matching the interest filter, cheapest per m² first (flats and houses"
    " per m² of usable area, then plots per m² of plot area). Flags mark unknown values that did"
    " not exclude the listing.",
    sql=f"""
select
  title                                                         as "Title",
  property_type                                                 as "Type",
  price_czk                                                     as "Price (CZK)",
  {m2_price()}
                                                                as "CZK/m²",
  usable_area_m2                                                as "Usable m²",
  land_area_m2                                                  as "Land m²",
  disposition                                                   as "Disposition",
  url,
  case when floor_np is not null or floors_total is not null
       then coalesce(floor_np::text, '?') || '/' || coalesce(floors_total::text, '?') end
                                                                as "Floor (NP/total)",
  top_floor                                                     as "Top floor",
{FEATURE_COLUMNS},
  city                                                          as "City",
  district                                                      as "District",
  days_on_market                                                as "Days on market",
  price_change_pct                                              as "Price change %",
  array_to_string(flags, ', ')                                  as "Flags"
from {VIEW}
where true {TYPE_CLAUSE}
order by {m2_order()}, price_czk asc nulls last, listing_id
""",
    tags=(TYPE_TAG,),
    viz=table_viz(),
)

# Plots in the interest set: the LAND profile (INTEREST_LAND_MIN_PRICE_CZK and
# INTEREST_LAND_MAX_PRICE_CZK;
# feature/land-use) keeps building plots and plots of unknown kind; the card drops "other kind"
# plots itself too, so it shows building plots whatever the view does. Empty while the interest
# views have no LAND rows.
PLOTS = Card(
    name="My interest: building plots",
    requires=VIEW,
    description="Building plots in the interest set (LAND profile, price limits"
    " INTEREST_LAND_MIN_PRICE_CZK / INTEREST_LAND_MAX_PRICE_CZK, if set; plots on request or without a price stay,"
    " flagged), cheapest per m² of plot area first. Kind: building plot (the listing says so) or"
    " unknown (it does not say). Empty until the interest views include plots.",
    sql=f"""
select
  title                                                         as "Title",
  price_czk                                                     as "Price (CZK)",
  land_area_m2                                                  as "Plot m²",
  {plot_price_per_m2()}
                                                                as "CZK/m²",
  {kind()}
                                                                as "Kind",
  url,
  city                                                          as "City",
  district                                                      as "District",
  locality_text                                                 as "Locality",
  source                                                        as "Site",
  days_on_market                                                as "Days on market",
  price_change_pct                                              as "Price change %",
  array_to_string(flags, ', ')                                  as "Flags"
from {VIEW}
where {building_plot()} {TYPE_CLAUSE}
order by {plot_price_per_m2()} asc nulls last, price_czk asc nulls last, listing_id
""",
    tags=(TYPE_TAG,),
    viz=table_viz(),
)

DROPS = Card(
    name="My interest: price drops",
    requires=VIEW,
    description="Interest listings whose price fell since the tracker first saw them.",
    sql=f"""
select
  title                                    as "Title",
  property_type                            as "Type",
  city                                     as "City",
  first_price_czk                          as "First price (CZK)",
  price_czk                                as "Current price (CZK)",
  first_price_czk - price_czk              as "Drop (CZK)",
  price_change_pct                         as "Price change %",
  days_on_market                           as "Days on market",
  url
from {VIEW}
where price_change_pct < 0 {TYPE_CLAUSE}
order by price_change_pct asc, listing_id
""",
    tags=(TYPE_TAG,),
    viz=table_viz(),
)

NOTE = Text("""\
## My interest
Listings that match the interest filter set in `.env` (`INTEREST_*` keys; the app writes them \
to the profile on the right at startup). A limit only excludes a listing when its value is \
known: unknown prices, floors or areas show up as **flags** instead. Change the filter in \
`.env` and restart the scraper. **Building plots** (LAND, with the price limits `INTEREST_LAND_MIN_PRICE_CZK` and `INTEREST_LAND_MAX_PRICE_CZK`) have \
their own table below; their CZK/m² is per m² of plot area. Back to \
[Explore listings](<<Explore listings>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Listings matching the interest filter (INTEREST_* in .env), building plots"
    " apart.",
    filters=[
        Filter("property_type", "Property type", "property_type", values=PROPERTY_TYPES),
    ],
    layout=rows(
        [(NOTE, 12, 5), (PROFILE, 12, 5)],
        [(BY_TYPE, 14, 4), (PROPERTIES_BY_TYPE, 10, 4)],
        [(LISTINGS, 24, 14)],
        [(PLOTS, 24, 10)],
        [(DROPS, 24, 7)],
    ),
)
