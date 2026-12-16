"""Sold calibration: how well "removed => probably sold" matches RE/MAX's confirmed SOLD badges.

Reads listing, v_removed_listings (R__10, with property_id / relisted of P2-A) and
listing.property_id. Probably sold = removed while no other listing of the property is still
online (reviews R1 #4, #5; spec.removal_outcome); being relisted is information only.
Only RE/MAX marks sales (status SOLD_CONFIRMED, evidence remax_sold_badge). A listing sold before
tracking (sold_before_tracking) has no removal date of its own: it is counted apart everywhere and
never in a rate or a number of days. Every rate stands next to its counts (k of N); N is small.
"""

from spec import (
    PROPERTY_TYPES,
    SOURCES,
    Card,
    Dashboard,
    Filter,
    Stack,
    Tag,
    Text,
    bar_viz,
    property_link,
    removal_outcome,
    rows,
    sql_list,
    still_listed_elsewhere,
    table_viz,
)

NAME = "Sold calibration"

TYPE_TAG = Tag("property_type", "Property type", "text")
TYPE_R = "[[and r.property_type = upper({{property_type}})]]"
SOURCE_VALUES = ", ".join(f"('{s}', {i})" for i, s in enumerate(SOURCES, start=1))
SITE_LABEL = "case when s.source = 'remax' then 'RE/MAX' else s.source end"
# Outcome of a listing that left the market (v_removed_listings aliased r): probably sold, still
# listed elsewhere, sold (RE/MAX badge) or gone before tracking.
OUTCOME = removal_outcome("r", "listing_id")

BY_SOURCE = Card(
    name="Sold calibration: removals and confirmed sales by site",
    description="Per site: listings that left the market while tracked, split into probably sold"
    " (no other listing of the property online), still listed elsewhere and sold badge; relisted"
    " is information only. Only RE/MAX shows sold badges, so the confirmed share exists for RE/MAX"
    " only. Listings sold before tracking are counted apart.",
    sql=f"""
with s(source, pos) as (values {SOURCE_VALUES}),
r as (
  select
    r.source, r.status, r.sold_before_tracking as sbt, r.relisted_at is not null as relisted,
    {still_listed_elsewhere("r")} as elsewhere
  from listing r
  where r.property_type in {sql_list(PROPERTY_TYPES)} {TYPE_R}
),
t as (
  select
    s.pos,
    s.source,
    count(r.source)                                                          as listings,
    count(r.source) filter (where r.status in ('REMOVED', 'SOLD_CONFIRMED') and not r.sbt)
                                                                             as left_market,
    count(r.source) filter (where r.status = 'REMOVED' and not r.sbt and not r.elsewhere)
                                                                             as probably_sold,
    count(r.source) filter (where r.status = 'REMOVED' and not r.sbt and r.elsewhere)
                                                                             as elsewhere,
    count(r.source) filter (where r.status = 'SOLD_CONFIRMED' and not r.sbt) as sold,
    count(r.source) filter (where r.relisted)                                as relisted,
    count(r.source) filter (where r.sbt)                                     as sbt
  from s
  left join r on r.source = s.source
  group by rollup ((s.source, s.pos))
)
select
  coalesce({SITE_LABEL.replace("s.source", "t.source")}, 'All')            as "Site",
  t.listings                                                               as "Listings",
  t.left_market                                                            as "Left the market while tracked",
  t.probably_sold                                                          as "Probably sold",
  t.elsewhere                                                              as "Still listed elsewhere",
  t.sold                                                                   as "Sold badge",
  t.relisted                                                               as "Relisted (info)",
  case when t.source = 'remax' then t.sold || ' of ' || t.left_market end  as "Confirmed sold (k of N)",
  case when t.source = 'remax'
       then round(100.0 * t.sold / nullif(t.left_market, 0), 1) end        as "Confirmed %",
  t.sbt                                                                    as "Sold before tracking (apart)"
from t
order by t.pos nulls last
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

CROSS_CHECK = Card(
    name="Sold calibration: removals cross-checked with RE/MAX",
    description="Removals (while tracked) on the other sites of properties that RE/MAX also lists:"
    " what RE/MAX says about the same property. RE/MAX sold confirms the removal as a sale; still"
    " for sale on RE/MAX contradicts it (the removal is then still listed elsewhere).",
    sql=f"""
with s(source, pos) as (values {SOURCE_VALUES}),
x as (
  select r.source, m.status as remax_status
  from listing r
  join listing m on m.property_id = r.property_id and m.source = 'remax'
  where r.source <> 'remax' and r.status = 'REMOVED' and not r.sold_before_tracking {TYPE_R}
),
t as (
  select
    s.pos,
    s.source,
    count(x.source)                                                          as n,
    count(x.source) filter (where x.remax_status = 'SOLD_CONFIRMED')         as sold,
    count(x.source) filter (where x.remax_status in ('ACTIVE', 'MISSING'))   as active,
    count(x.source) filter (where x.remax_status = 'REMOVED')                as removed
  from s
  left join x on x.source = s.source
  where s.source <> 'remax'
  group by rollup ((s.source, s.pos))
)
select
  coalesce(t.source, 'All')                                     as "Removed on",
  t.n                                                           as "Removals with a RE/MAX listing",
  t.sold                                                        as "RE/MAX: sold",
  t.active                                                      as "RE/MAX: still for sale",
  t.removed                                                     as "RE/MAX: gone, no badge",
  t.sold || ' of ' || t.n                                       as "Confirmed (k of N)",
  round(100.0 * t.sold / nullif(t.n, 0), 1)                     as "Confirmed %"
from t
order by t.pos nulls last
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

# A RE/MAX sale and the property's listings on other sites. The sale date is the sold card's
# removal; for a card sold before tracking it is unknown, and the day RE/MAX was first seen
# saying sold (the sale was then at the latest) stands in.
SALES_CTE = f"""\
sales as (
  select
    r.property_id,
    r.id                                                          as sold_id,
    r.url                                                         as sold_url,
    r.property_type,
    r.sold_before_tracking                                        as sbt,
    ((case when r.sold_before_tracking then r.first_seen_at else r.removed_at end)
      at time zone 'Europe/Prague')::date                         as sale_day
  from listing r
  where r.source = 'remax' and r.status = 'SOLD_CONFIRMED' {TYPE_R}
),
others as (
  select
    sa.*,
    o.id, o.source, o.status, o.url, o.price_czk,
    (o.first_seen_at at time zone 'Europe/Prague')::date          as first_seen,
    (o.last_seen_at at time zone 'Europe/Prague')::date           as last_seen,
    case when o.status in ('REMOVED', 'SOLD_CONFIRMED') and not o.sold_before_tracking
         then (o.removed_at at time zone 'Europe/Prague')::date end as removed_day
  from sales sa
  join listing o on o.property_id = sa.property_id and o.id <> sa.sold_id and o.source <> 'remax'
)"""

AFTER_SALE = Card(
    name="Sold calibration: other sites after a RE/MAX sale",
    description="Properties with a RE/MAX SOLD listing: what their listings on other sites did."
    " Days count from the sale, or, for a sale before tracking, from the day RE/MAX was first seen"
    " saying sold (the sale was then at the latest).",
    sql=f"""
with {SALES_CTE}
select
  case when g.sbt then 'before tracking (date unknown)' else 'while tracked' end
                                                                        as "RE/MAX sale",
  (select count(*) from sales sa where sa.sbt = g.sbt)                  as "Sold RE/MAX listings",
  (select count(distinct o.property_id) from others o where o.sbt = g.sbt)
                                                                        as "… also on other sites",
  count(o.id)                                                           as "Other listings",
  count(o.id) filter (where o.status in ('ACTIVE', 'MISSING'))          as "Still for sale",
  count(o.id) filter (where o.removed_day < o.sale_day)                 as "Removed before the sale",
  count(o.id) filter (where o.removed_day >= o.sale_day)                as "Removed on or after it",
  round((percentile_cont(0.5) within group (order by o.removed_day - o.sale_day))::numeric, 1)
                                                                        as "Median days sale → removal",
  max(current_date - o.sale_day) filter (where o.status in ('ACTIVE', 'MISSING'))
                                                                        as "Still listed, days after"
from (values (false), (true)) g(sbt)
left join others o on o.sbt = g.sbt
group by g.sbt
order by g.sbt
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

AFTER_SALE_LISTINGS = Card(
    name="Sold calibration: RE/MAX sales, listing by listing",
    description="Each listing on another site of a property that RE/MAX marks sold.",
    sql=f"""
with {SALES_CTE}
select
  o.property_id,
  o.property_type                                                       as "Type",
  case when o.sbt then 'before tracking' else 'while tracked' end       as "RE/MAX sale",
  o.sale_day                                                            as "Sale (or first seen sold)",
  o.sold_url,
  o.source                                                              as "Other site",
  o.status                                                              as "Status there",
  o.first_seen                                                          as "First seen there",
  o.last_seen                                                           as "Last seen there",
  o.removed_day                                                         as "Removed there",
  coalesce(o.removed_day, current_date) - o.sale_day                    as "Days after the sale",
  o.price_czk                                                           as "Price there (CZK)",
  o.url
from others o
order by o.sale_day desc, o.property_id, o.source
""",
    tags=(TYPE_TAG,),
    viz=table_viz(
        links=("sold_url", "url"),
        columns={**property_link(), "sold_url": {"column_title": "RE/MAX listing"},
                 "url": {"column_title": "Other listing"}},
    ),
)

DAYS = Card(
    name="Sold calibration: days on market until removal",
    description="Days from first seen to removal, per site and outcome (probably sold, still listed"
    " elsewhere, sold badge; listings that left the market while tracked). Sold before tracking:"
    " no days of its own, counted apart.",
    sql=f"""
select
  case when grouping(r.source) = 1 then 'All' when r.source = 'remax' then 'RE/MAX'
       else r.source end                                                   as "Site",
  r.outcome                                                                as "Outcome",
  count(*) filter (where not r.sold_before_tracking)                       as "N (tracked)",
  round((percentile_cont(0.25) within group (order by r.days_on_market))::numeric, 1)
                                                                           as "25th pct days",
  round((percentile_cont(0.5) within group (order by r.days_on_market))::numeric, 1)
                                                                           as "Median days",
  round((percentile_cont(0.75) within group (order by r.days_on_market))::numeric, 1)
                                                                           as "75th pct days",
  max(r.days_on_market)                                                    as "Max days",
  count(*) filter (where r.sold_before_tracking)                           as "Sold before tracking (apart)"
from (
  select r.*, {OUTCOME} as outcome
  from v_removed_listings r
  where true {TYPE_R}
) r
group by grouping sets ((r.source, r.outcome), (r.outcome))
order by grouping(r.source), r.source, r.outcome
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

DAYS_CHART = Card(
    name="Sold calibration: days on market until removal, distribution",
    display="bar",
    description="Listings that left the market while tracked (any outcome), by days on market.",
    sql=f"""
with b(bucket, lo, hi, pos) as (
  values ('0–7', 0, 7, 1), ('8–30', 8, 30, 2), ('31–90', 31, 90, 3), ('91–180', 91, 180, 4),
         ('181–365', 181, 365, 5), ('over 365', 366, 1010000, 6)
),
x as (
  select r.days_on_market as d
  from v_removed_listings r
  where not r.sold_before_tracking {TYPE_R}
)
select b.bucket as "Days on market", count(x.d) as "Listings"
from b
left join x on x.d between b.lo and b.hi
group by b.bucket, b.pos
order by b.pos
""",
    tags=(TYPE_TAG,),
    viz=bar_viz(["Days on market"], ["Listings"], y_title="Listings") | {"graph.show_values": True},
)

PRICES = Card(
    name="Sold calibration: first vs last asking price",
    description="First and last asking price of listings that left the market while tracked, per"
    " site and outcome (probably sold, still listed elsewhere, sold badge). Discount = first minus"
    " last, in % of first (positive = reduced).",
    sql=f"""
select
  case when grouping(r.source) = 1 then 'All' when r.source = 'remax' then 'RE/MAX'
       else r.source end                                                   as "Site",
  r.outcome                                                                as "Outcome",
  count(*) filter (where not r.sold_before_tracking)                       as "N (tracked)",
  count(r.discount_pct) filter (where not r.sold_before_tracking)          as "With both prices",
  round(percentile_cont(0.5) within group (order by r.first_price_czk)
        filter (where not r.sold_before_tracking))::bigint                 as "Median first price (CZK)",
  round(percentile_cont(0.5) within group (order by r.last_price_czk)
        filter (where not r.sold_before_tracking))::bigint                 as "Median last price (CZK)",
  round((percentile_cont(0.5) within group (order by r.discount_pct)
        filter (where not r.sold_before_tracking))::numeric, 1)            as "Median discount %",
  (count(*) filter (where r.discount_pct > 0 and not r.sold_before_tracking)) || ' of '
    || (count(r.discount_pct) filter (where not r.sold_before_tracking))   as "Reduced (k of N)",
  (count(*) filter (where r.discount_pct < 0 and not r.sold_before_tracking)) || ' of '
    || (count(r.discount_pct) filter (where not r.sold_before_tracking))   as "Raised (k of N)",
  count(*) filter (where r.sold_before_tracking)                           as "Sold before tracking (apart)"
from (
  select r.*, {OUTCOME} as outcome
  from v_removed_listings r
  where true {TYPE_R}
) r
group by grouping sets ((r.source, r.outcome), (r.outcome))
order by grouping(r.source), r.source, r.outcome
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

NOTE = Text("""\
## Is "removed" a sale?
A listing is **removed** when the crawls stop finding it. It is **probably sold** when no \
other listing of the same property is still online; otherwise it is **still listed \
elsewhere** (e.g. gone from idnes, still on bazos, or relisted and online again). Being \
relisted alone decides nothing. Only **RE/MAX** says "sold" (a SOLD badge): these cards check \
the guess against it. Read every rate together with its **N**: so far N is tiny.

- **By site:** of the RE/MAX listings that left the market while tracked, how many carried the \
badge (*Confirmed*).
- **Cross-check:** removals on idnes, bezrealitky or bazos of properties that RE/MAX also lists: \
does RE/MAX say sold?
- **After a RE/MAX sale:** did the other sites take their listings down, and when?
- **Days on market** and **first vs last asking price** per outcome.

**Sold before tracking** (so far every RE/MAX sale: the card already said sold when the \
tracker first saw it) has no removal date, so it never enters a rate or a number of days; \
the *apart* columns count them. *After a RE/MAX sale* uses the day RE/MAX was first seen saying \
sold instead of their sale date. See also [Relists](<<Relists>>) and \
[Removed / probably sold](<<Removed / probably sold>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Removed vs RE/MAX's confirmed sales: per site, cross-checked by property, after a"
    " sale, days on market and price change, with N next to every rate.",
    filters=[
        Filter("property_type", "Property type", "property_type", values=PROPERTY_TYPES),
    ],
    layout=rows(
        [(NOTE, 12, 11), Stack(12, ((BY_SOURCE, 6), (CROSS_CHECK, 5)))],
        [(AFTER_SALE, 24, 4)],
        [(AFTER_SALE_LISTINGS, 24, 6)],
        [(DAYS, 14, 7), (DAYS_CHART, 10, 7)],
        [(PRICES, 24, 7)],
    ),
)
