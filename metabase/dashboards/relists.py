"""Relists: removals that a later listing of the same property followed (P2-A): re-posts.

Being relisted is information only (review R1 #4): a removal is probably sold only when no other
listing of its property is still online (spec.still_listed_elsewhere).

Reads v_rpt_relists (R__50) and listing. There are no relists yet: every listing so far comes from
a site's first crawl, which counts as already on sale when tracking began. The cards are built to
show zeros (fixed rows) or an explicit "No relists yet" row rather than an empty grid.
"""

from spec import (
    PROPERTY_TYPES,
    SOURCES,
    Card,
    Dashboard,
    Filter,
    Tag,
    Text,
    bar_viz,
    property_link,
    rows,
    still_listed_elsewhere,
    table_viz,
)

NAME = "Relists"
VIEW = "v_rpt_relists"

TYPE_TAG = Tag("property_type", "Property type", "text")
TYPE_R = "[[and r.property_type = upper({{property_type}})]]"
SOURCE_VALUES = ", ".join(f"('{s}', {i})" for i, s in enumerate(SOURCES, start=1))
SITE_LABEL = "case when s.source = 'remax' then 'RE/MAX' else s.source end"

COUNT = Card(
    name="Relists: relisted removals",
    display="scalar",
    requires=VIEW,
    description="Removals that a later listing of the same property followed within the relist"
    " window: re-posts. While the new listing is online the removal counts as still listed"
    " elsewhere, not as probably sold.",
    sql=f"select count(*) as \"Relisted removals\" from {VIEW} r where true {TYPE_R}",
    tags=(TYPE_TAG,),
)

BY_SOURCE = Card(
    name="Relists: removals and relists by site",
    description="Per site: listings that left the market while tracked, how many of them were"
    " relisted (information), and the removals that are probably sold (no other listing of the"
    " property online) or still listed elsewhere. Listings sold before tracking have no removal of"
    " their own and are counted apart.",
    sql=f"""
with s(source, pos) as (values {SOURCE_VALUES}),
r as (
  select
    r.source, r.status, r.relisted_at is not null as relisted, r.sold_before_tracking as sbt,
    {still_listed_elsewhere("r")} as elsewhere
  from listing r
  where r.status in ('REMOVED', 'SOLD_CONFIRMED') {TYPE_R}
),
t as (
  select
    s.pos,
    {SITE_LABEL}                                                         as site,
    count(r.source) filter (where not r.sbt)                             as removals,
    count(r.source) filter (where r.relisted)                            as relisted,
    count(r.source) filter (where r.status = 'REMOVED' and not r.sbt and not r.elsewhere)
                                                                         as probably_sold,
    count(r.source) filter (where r.status = 'REMOVED' and not r.sbt and r.elsewhere)
                                                                         as elsewhere,
    count(r.source) filter (where r.sbt)                                 as sbt
  from s
  left join r on r.source = s.source
  group by rollup ((s.source, s.pos))
)
select
  coalesce(t.site, 'All')                                                as "Site",
  t.removals                                                             as "Removals while tracked",
  t.relisted                                                             as "Relisted",
  t.relisted || ' of ' || t.removals                                     as "Relisted (k of N)",
  round(100.0 * t.relisted / nullif(t.removals, 0), 1)                   as "Relisted %",
  t.probably_sold                                                        as "Probably sold",
  t.elsewhere                                                            as "Still listed elsewhere",
  t.sbt                                                                  as "Sold before tracking (apart)"
from t
order by t.pos nulls last
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

_ROUTE_COLUMNS = ",\n".join(
    f"  count(x.relist_source) filter (where x.relist_source = '{s}')"
    f" as \"Relisted on {'RE/MAX' if s == 'remax' else s}\""
    for s in SOURCES
)
ROUTES = Card(
    name="Relists: removed on, relisted on",
    requires=VIEW,
    description="Relists per site of the removed listing (rows) and of the new listing (columns).",
    sql=f"""
with s(source, pos) as (values {SOURCE_VALUES}),
x as (select r.removed_source, r.relist_source from {VIEW} r where true {TYPE_R})
select
  {SITE_LABEL} as "Removed on",
{_ROUTE_COLUMNS}
from s
left join x on x.removed_source = s.source
group by s.source, s.pos
order by s.pos
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

DAYS = Card(
    name="Relists: days between removal and relist",
    display="bar",
    requires=VIEW,
    description="Days from the removal to the new listing's appearance (it may appear up to 3 days"
    " before the removal is recorded).",
    sql=f"""
with b(bucket, lo, hi, pos) as (
  values ('before the removal', -100000, -1, 1), ('0–7', 0, 7, 2), ('8–14', 8, 14, 3),
         ('15–30', 15, 30, 4), ('31–60', 31, 60, 5), ('over 60', 61, 100000, 6)
),
x as (select r.days_to_relist as d from {VIEW} r where true {TYPE_R})
select b.bucket as "Days to relist", count(x.d) as "Relists"
from b
left join x on x.d between b.lo and b.hi
group by b.bucket, b.pos
order by b.pos
""",
    tags=(TYPE_TAG,),
    viz=bar_viz(["Days to relist"], ["Relists"], y_title="Relists"),
)

PRICES = Card(
    name="Relists: price at removal vs relist",
    requires=VIEW,
    description="The removed listing's last asking price against the new listing's first one.",
    sql=f"""
select
  count(*)                                                                as "Relists",
  count(r.price_change_pct)                                               as "With both prices",
  count(*) filter (where r.price_change_pct < 0)                          as "Cheaper on relist",
  count(*) filter (where r.price_change_pct = 0)                          as "Same price",
  count(*) filter (where r.price_change_pct > 0)                          as "Dearer on relist",
  round((percentile_cont(0.5) within group (order by r.price_change_pct))::numeric, 1)
                                                                          as "Median change %",
  round((percentile_cont(0.5) within group (order by r.days_to_relist))::numeric, 1)
                                                                          as "Median days to relist"
from {VIEW} r
where true {TYPE_R}
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

LISTINGS = Card(
    name="Relists: relisted removals, one by one",
    requires=VIEW,
    description="Each relisted removal with the listing that followed it, newest relist first. Shows"
    " one 'No relists yet' row while there are none.",
    sql=f"""
with x as (
  select
    r.property_id,
    r.property_type                                       as "Type",
    r.removed_source                                      as "Removed on",
    (r.removed_at at time zone 'Europe/Prague')::date     as "Removed",
    r.removed_status                                      as "Status",
    r.price_at_removal_czk                                as "Price at removal (CZK)",
    r.removed_url,
    r.relist_source                                       as "Relisted on",
    (r.relisted_at at time zone 'Europe/Prague')::date    as "Relisted",
    r.days_to_relist                                      as "Days to relist",
    r.relist_first_price_czk                              as "Price at relist (CZK)",
    r.price_change_pct                                    as "Change %",
    r.relist_price_czk                                    as "Price now (CZK)",
    r.relist_status                                       as "New listing now",
    r.relist_url
  from {VIEW} r
  where true {TYPE_R}
)
select * from x
union all
select null, null, 'No relists yet (see the note)', null, null, null, null, null, null, null,
       null, null, null, null, null
where not exists (select 1 from x)
order by 9 desc nulls last, 1
""",
    tags=(TYPE_TAG,),
    viz=table_viz(
        links=("removed_url", "relist_url"),
        columns={**property_link(), "removed_url": {"column_title": "Removed listing"},
                 "relist_url": {"column_title": "New listing"}},
    ),
)

NOTE = Text("""\
## Relists: re-posts
A **relist** is a removal that a later listing of the **same property** followed: the new \
listing appeared from 3 days before to 60 days after the removal, on any site. The seller \
re-posted it (often at a new price). Being relisted is information: while the new listing is \
online the property is **still listed elsewhere**, so the removal is not *probably sold*; once \
every listing of the property is gone, it is (*Removed / probably sold*, *Sold calibration*).

**None so far, and that is expected.** All data so far comes from each site's first crawl, and \
a listing seen in a site's first crawl counts as already on sale when tracking began, never as \
a relist. Relists can only appear now that the daily crawls find new listings. These cards then \
fill by themselves; until then they show zeros and a *No relists yet* row. Back to \
[Removed / probably sold](<<Removed / probably sold>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Removals followed by a new listing of the same property (re-posts): how many, after"
    " how long, at what price, on which sites.",
    filters=[
        Filter("property_type", "Property type", "property_type", values=PROPERTY_TYPES),
    ],
    layout=rows(
        [(NOTE, 16, 7), (COUNT, 8, 7)],
        [(BY_SOURCE, 14, 6), (PRICES, 10, 6)],
        [(DAYS, 12, 6), (ROUTES, 12, 6)],
        [(LISTINGS, 24, 8)],
    ),
)
