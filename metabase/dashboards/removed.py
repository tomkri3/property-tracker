"""Removed / probably sold: listings that left the market (v_removed_listings, owner 0B).

Probably sold (reviews R1 #4, #5): a removed listing whose property is not listed on any other
site any more (spec.removal_outcome); for a property, status REMOVED (every listing gone, none
sold-confirmed). Being relisted is information only.
"""

from spec import (
    PROPERTY_TYPES,
    Card,
    Dashboard,
    Filter,
    Tag,
    Text,
    m2_price,
    removal_outcome,
    rows,
    still_listed_elsewhere,
    table_viz,
)

NAME = "Removed / probably sold"

TYPE_TAG = Tag("property_type", "Property type", "text")
TYPE_CLAUSE = "[[and property_type = upper({{property_type}})]]"
TYPE_R = "[[and r.property_type = upper({{property_type}})]]"

COUNT = Card(
    name="Removed: listings removed or sold",
    display="scalar",
    sql=f"""select count(*) as "Removed or sold" from v_removed_listings where true {TYPE_CLAUSE}""",
    tags=(TYPE_TAG,),
)

PROPERTIES = Card(
    name="Removed: properties by outcome",
    requires="v_property",
    description="Properties with a removed or sold listing. Probably sold = every listing gone and"
    " none sold-confirmed (status REMOVED). Gone from a site but still listed elsewhere = another"
    " listing of the property is still online (also a RE/MAX card marked sold while another site"
    " still lists it). Relisted is information only.",
    sql=f"""
select
  case when p.status = 'SOLD_CONFIRMED' then 'Sold (RE/MAX badge)'
       when p.status = 'REMOVED' then 'Probably sold (every listing gone)'
       else 'Gone from a site, still listed elsewhere' end      as "Outcome",
  count(*)                                                      as "Properties",
  sum(p.listing_count)                                          as "Listings",
  count(*) filter (where p.relisted)                            as "Relisted (info)"
from v_property p
where (p.status in ('REMOVED', 'SOLD_CONFIRMED')
       or exists (select 1 from listing l
                  where l.property_id = p.property_id
                    and l.status in ('REMOVED', 'SOLD_CONFIRMED')))
  [[and p.property_type = upper({{{{property_type}}}})]]
group by 1
order by 1
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

LISTINGS = Card(
    name="Removed: removed listings",
    description="Listings with status REMOVED or SOLD_CONFIRMED, newest removal first; listings"
    " already sold when first seen (no removal date) last. Outcome: probably sold, still listed"
    " elsewhere (another listing of the same property is still online), sold (RE/MAX badge) or"
    " gone before tracking.",
    sql=f"""
select
  r.title                                                as "Title",
  r.property_type                                        as "Type",
  r.disposition                                          as "Disposition",
  r.city                                                 as "City",
  r.district                                             as "District",
  r.last_price_czk                                       as "Last asking price (CZK)",
  r.first_price_czk                                      as "First price (CZK)",
  r.discount_czk                                         as "Discount (CZK)",
  r.discount_pct                                         as "Discount %",
  {m2_price("r", "last_price_czk")}
                                                         as "CZK/m² (last)",
  r.days_on_market                                       as "Days on market",
  (r.removed_at at time zone 'Europe/Prague')::date      as "Removed on",
  r.status                                               as "Status",
  {removal_outcome("r", "listing_id")}
                                                         as "Outcome",
  case when {still_listed_elsewhere("r", "listing_id")} then 'yes' end
                                                         as "Still listed elsewhere",
  r.removal_evidence                                     as "Evidence",
  r.last_detail_status                                   as "Last detail status",
  r.url
from v_removed_listings r
where true {TYPE_R}
order by r.removed_at desc nulls last, r.listing_id
""",
    tags=(TYPE_TAG,),
    viz=table_viz(),
)

BY_DISTRICT = Card(
    name="Removed: by district and type",
    description="Removed listings per okres and type: probably sold vs still listed elsewhere vs"
    " sold, median last asking price, days on market and discount. Listings already sold or gone"
    " when first seen are left out.",
    sql=f"""
select
  coalesce(r.district, '(unknown)')                                          as "District",
  r.property_type                                                            as "Type",
  count(*)                                                                   as "Removed",
  count(*) filter (where r.status = 'SOLD_CONFIRMED')                        as "Sold (confirmed)",
  count(*) filter (where r.status = 'REMOVED'
                     and not {still_listed_elsewhere("r", "listing_id")})   as "Probably sold",
  count(*) filter (where r.status = 'REMOVED'
                     and {still_listed_elsewhere("r", "listing_id")})       as "Still listed elsewhere",
  round(percentile_cont(0.5) within group (order by r.last_price_czk))::bigint
                                                                             as "Median last price (CZK)",
  round(percentile_cont(0.5) within group (order by {m2_price("r", "last_price_czk")}))::bigint
                                                                             as "Median CZK/m²",
  round(percentile_cont(0.5) within group (order by r.days_on_market))::int  as "Median days on market",
  round((percentile_cont(0.5) within group (order by r.discount_pct))::numeric, 1)
                                                                             as "Median discount %"
from v_removed_listings r
where not r.sold_before_tracking {TYPE_R}
group by 1, 2
order by 1, 2
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

NOTE = Text("""\
## Removed ≠ sold
A listing is **removed** when complete crawls stop finding it (or its page says it is gone). \
The seller may have sold it, withdrawn it, or re-listed it elsewhere, so treat these as \
*probably sold* at best. A removal whose property is **still listed elsewhere** (another site \
still shows it) is not counted as probably sold; a relist that is still online counts as \
listed elsewhere. **SOLD_CONFIRMED** means the portal itself said "sold". The price is \
the **last asking price**, never a transaction price. *Evidence* says how the removal was \
established; *discount* is first minus last asking price. A listing that was already sold \
(or gone) when the tracker first saw it (*sold before tracking*) has no removal date or days on market, \
is listed last and is left out of the district table. *Properties by outcome* counts flats, \
houses and plots once, however many listings they had; see also \
[Sold calibration](<<Sold calibration>>) and [Relists](<<Relists>>). CZK/m² is per m² of usable \
area, for plots per m² of plot area. Back to [Explore listings](<<Explore listings>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Listings that left the market, at their last asking price. Removed is not sold.",
    filters=[
        Filter("property_type", "Property type", "property_type", values=PROPERTY_TYPES),
    ],
    layout=rows(
        [(NOTE, 12, 7), (COUNT, 4, 7), (PROPERTIES, 8, 7)],
        [(LISTINGS, 24, 12)],
        [(BY_DISTRICT, 24, 8)],
    ),
)
