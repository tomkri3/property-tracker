"""Cross-site duplicates: which listings the matcher (P2-A) grouped into one property, and how sure.

Reads v_rpt_property_pairs (R__50: every pair of listings of the same property, side by side,
with the rule and evidence that link them), property_match and v_property. A property with n
listings gives n(n-1)/2 pairs; a link is one property_match row that joined a listing to another.
"""

from itertools import combinations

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
    rows,
    table_viz,
)

NAME = "Cross-site duplicates"
PAIRS = "v_rpt_property_pairs"

RULES = ("AGENCY_REF", "GPS_AREA", "GPS_APPROX_PRICE", "CITY_AREA")
# Every cross-site pair label, as v_rpt_property_pairs writes it (sources in alphabetical order).
SITE_PAIRS = tuple(f"{a} + {b}" for a, b in combinations(sorted(SOURCES), 2))
SOURCE_VALUES = ", ".join(f"('{s}', {i})" for i, s in enumerate(SOURCES, start=1))

TYPE_TAG = Tag("property_type", "Property type", "text")
RULE_TAG = Tag("rule", "Rule", "text")
PAIR_TAG = Tag("site_pair", "Site pair", "text")
# For the pair view aliased x. Rule and site pair are multi-select variables ('a', 'b'). A pair
# linked through a third listing has no rule, so a rule filter leaves it out.
TYPE_X = "[[and x.property_type = upper({{property_type}})]]"
RULE_X = "[[and x.rule in ({{rule}})]]"
PAIR_X = "[[and x.site_pair in ({{site_pair}})]]"
TYPE_L = "[[and l.property_type = upper({{property_type}})]]"

PROPERTIES = Card(
    name="Duplicates: properties",
    display="scalar",
    requires="v_property",
    description="Properties: every listing belongs to exactly one.",
    sql="select count(*) as \"Properties\" from v_property"
    " where true [[and property_type = upper({{property_type}})]]",
    tags=(TYPE_TAG,),
)

PAIR_COUNT = Card(
    name="Duplicates: cross-site pairs",
    display="scalar",
    requires=PAIRS,
    description="Pairs of listings on two different sites that show the same property (a property"
    " on three sites gives three pairs).",
    sql=f"select count(*) as \"Cross-site pairs\" from {PAIRS} x where not x.same_source {TYPE_X}",
    tags=(TYPE_TAG,),
)

TRIPLES = Card(
    name="Duplicates: properties with 3+ listings",
    display="scalar",
    requires="v_property",
    sql="select count(*) as \"3+ listings\" from v_property"
    " where listing_count >= 3 [[and property_type = upper({{property_type}})]]",
    tags=(TYPE_TAG,),
)

AMBIGUOUS = Card(
    name="Duplicates: ambiguous listings",
    display="scalar",
    description="Listings left on their own because two or more properties matched them equally"
    " well (property_match evidence 'ambiguous').",
    sql=f"""
select count(*) as "Ambiguous"
from property_match pm
join listing l on l.id = pm.listing_id
where pm.rule = 'ANCHOR' and pm.evidence -> 'ambiguous' is not null {TYPE_L}
""",
    tags=(TYPE_TAG,),
)

BY_LISTING_COUNT = Card(
    name="Duplicates: properties by number of listings",
    requires="v_property",
    description="How many listings each property has. Pairs = n(n-1)/2 per property.",
    sql="""
select
  case when grouping(n) = 1 then 'All' else n::text end         as "Listings per property",
  count(*)                                                       as "Properties",
  sum(n)                                                         as "Listings",
  sum(n * (n - 1) / 2)                                           as "Pairs"
from (
  select listing_count as n
  from v_property
  where true [[and property_type = upper({{property_type}})]]
) p
group by rollup (n)
order by grouping(n), n
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

BY_SITE_PAIR = Card(
    name="Duplicates: pairs by site pair",
    display="row",
    requires=PAIRS,
    description="Pairs of listings of the same property, per pair of sites.",
    sql=f"""
select x.site_pair as "Site pair", count(*) as "Pairs"
from {PAIRS} x
where true {TYPE_X} {RULE_X}
group by 1
order by 2 desc, 1
""",
    tags=(TYPE_TAG, RULE_TAG),
    viz=bar_viz(["Site pair"], ["Pairs"]) | {"graph.show_values": True},
)

_MATRIX_COLUMNS = ",\n".join(
    f"  count(m.site) filter (where m.other = '{s}')"
    f"{' ' * (14 - len(s))}as \"{'RE/MAX' if s == 'remax' else s}\""
    for s in SOURCES
)
MATRIX = Card(
    name="Duplicates: site pair matrix",
    requires=PAIRS,
    description="Pairs per site and site (symmetric; the diagonal holds pairs on one site, which only"
    " a relist can give).",
    sql=f"""
with s(source, pos) as (values {SOURCE_VALUES}),
m as (
  select x.source_a as site, x.source_b as other from {PAIRS} x where true {TYPE_X} {RULE_X}
  union all
  select x.source_b, x.source_a from {PAIRS} x where x.source_a <> x.source_b {TYPE_X} {RULE_X}
)
select
  case when s.source = 'remax' then 'RE/MAX' else s.source end as "Site",
{_MATRIX_COLUMNS},
  count(m.site)                                                 as "All pairs"
from s
left join m on m.site = s.source
group by s.source, s.pos
order by s.pos
""",
    tags=(TYPE_TAG, RULE_TAG),
    viz=table_viz(links=()),
)

BY_RULE = Card(
    name="Duplicates: matches by rule",
    requires=PAIRS,
    description="Direct links per matching rule, strongest first, with the median differences"
    " between the two listings. CITY_AREA (no location: same city, area, disposition and price)"
    " is the weakest rule.",
    sql=f"""
with x as (
  select * from {PAIRS} x where x.direct {TYPE_X} {PAIR_X}
)
select
  case when grouping(x.rule) = 1 then 'All' else x.rule end                       as "Rule",
  case when grouping(x.rule) = 0 then max(x.confidence) end                       as "Confidence",
  count(*)                                                                         as "Links",
  round(100.0 * count(*) / nullif((select count(*) from x), 0), 1)                 as "% of links",
  count(*) filter (where x.property_type = 'FLAT')                                 as "Flats",
  count(*) filter (where x.property_type = 'HOUSE')                                as "Houses",
  count(*) filter (where x.property_type = 'LAND')                                 as "Plots",
  round((percentile_cont(0.5) within group (order by x.distance_m))::numeric)     as "Median distance (m)",
  round((percentile_cont(0.5) within group (order by x.price_diff_pct))::numeric, 1)
                                                                                   as "Median price difference %",
  round((percentile_cont(0.5) within group (order by x.area_diff_m2))::numeric, 1)
                                                                                   as "Median area difference (m²)",
  count(*) filter (where x.price_diff_pct > 10)                                    as "Price differs > 10%"
from x
group by rollup (x.rule)
order by grouping(x.rule), max(x.confidence) desc, 1
""",
    tags=(TYPE_TAG, PAIR_TAG),
    viz=table_viz(links=()),
)

CONFIDENCE = Card(
    name="Duplicates: confidence of the weakest link",
    display="bar",
    description="Properties with two or more listings, by the confidence of their weakest link"
    " (v_property.match_confidence) and the rule that gave it.",
    sql=f"""
with w as (
  select distinct on (pm.property_id) pm.property_id, pm.rule, pm.confidence
  from property_match pm
  join listing l on l.id = pm.listing_id
  where pm.rule <> 'ANCHOR' {TYPE_L}
  order by pm.property_id, pm.confidence, pm.listing_id
)
select to_char(w.confidence, 'FM0.00') || ' ' || w.rule as "Weakest link", count(*) as "Properties"
from w
group by w.confidence, w.rule
order by w.confidence, w.rule
""",
    tags=(TYPE_TAG,),
    viz=bar_viz(["Weakest link"], ["Properties"], y_title="Properties") | {"graph.show_values": True},
)

LEFT_ALONE = Card(
    name="Duplicates: listings kept apart",
    description="Listings that founded their own property although a candidate matched: ambiguous"
    " (two or more equally good properties) or refused by a conflict (same site, different area,"
    " land, disposition …). One listing can have several candidates.",
    sql=f"""
with a as (
  select pm.listing_id, pm.evidence
  from property_match pm
  join listing l on l.id = pm.listing_id
  where pm.rule = 'ANCHOR' {TYPE_L}
),
r as (
  select 'ambiguous' as reason, c ->> 'rule' as rule, a.listing_id
  from a, jsonb_array_elements(a.evidence -> 'ambiguous') c
  union all
  select 'refused: ' || coalesce(c ->> 'conflict', '?'), c ->> 'rule', a.listing_id
  from a, jsonb_array_elements(a.evidence -> 'refused') c
)
select
  r.reason                     as "Reason",
  r.rule                       as "Candidate rule",
  count(distinct r.listing_id) as "Listings",
  count(*)                     as "Candidates"
from r
group by r.reason, r.rule
order by r.reason = 'ambiguous' desc, count(distinct r.listing_id) desc, r.reason, r.rule
""",
    tags=(TYPE_TAG,),
    viz=table_viz(links=()),
)

PAIR_TABLE = Card(
    name="Duplicates: matched pairs side by side",
    requires=PAIRS,
    description="Every pair of listings of one property, the weakest first (then in a fixed"
    " shuffled order), to spot false merges: set Rule = CITY_AREA for the weakest rule. A pair"
    " without a rule was linked through a third listing.",
    sql=f"""
select
  coalesce(x.rule, 'via a third listing')                        as "Rule",
  x.confidence                                                   as "Confidence",
  x.site_pair                                                    as "Site pair",
  x.property_type                                                as "Type",
  x.source_a                                                     as "A: site",
  x.price_czk_a                                                  as "A: price (CZK)",
  x.usable_area_m2_a                                             as "A: m²",
  x.disposition_a                                                as "A: disposition",
  x.land_area_m2_a                                               as "A: land m²",
  x.city_a                                                       as "A: city",
  x.url_a,
  x.source_b                                                     as "B: site",
  x.price_czk_b                                                  as "B: price (CZK)",
  x.usable_area_m2_b                                             as "B: m²",
  x.disposition_b                                                as "B: disposition",
  x.land_area_m2_b                                               as "B: land m²",
  x.city_b                                                       as "B: city",
  x.url_b,
  x.price_diff_pct                                               as "Price difference %",
  x.area_diff_m2                                                 as "Area difference (m²)",
  round(x.distance_m)                                            as "Distance (m)",
  (x.evidence - 'matched_listing_id' - 'matched_source' - 'agency')::text
                                                                 as "Evidence",
  x.property_id,
  x.title_a                                                      as "A: title",
  x.title_b                                                      as "B: title"
from {PAIRS} x
where true {TYPE_X} {RULE_X} {PAIR_X}
order by x.confidence asc nulls first, md5(x.listing_id_a || '-' || x.listing_id_b)
""",
    tags=(TYPE_TAG, RULE_TAG, PAIR_TAG),
    viz=table_viz(
        links=("url_a", "url_b"),
        columns={**property_link(), "url_a": {"column_title": "A: listing"},
                 "url_b": {"column_title": "B: listing"}},
    ),
)

NOTE = Text("""\
## Same property, several listings
The matcher groups listings of one flat, house or plot into a **property** (strongest rule first):
- **AGENCY_REF**: the same agency reference number, same agency or close by;
- **GPS_AREA**: exact locations a few metres apart, about the same usable area, same \
disposition;
- **GPS_APPROX_PRICE**: as above with bazos's approximate location, and close prices;
- **CITY_AREA** (the weakest): no location; same city and usable area, same disposition, \
close prices.

The confidence of each rule is in *Matches by rule*; the exact thresholds are in \
docs/CONTRACTS.md §5.6.

It never joins two types or two listings of one site (unless a relist), nor listings that \
conflict (area, land, disposition, floor, city, distance, price). **Ambiguous** listings, with \
two equally good candidates, stay on their own. A **pair** is two listings of one property; a \
property on three sites gives three pairs, two of them linked directly. **Check for false \
merges** in the table at the bottom: set *Rule* to CITY_AREA and compare the two sides. \
Properties: [Properties (deduplicated)](<<Properties (deduplicated)>>).
""")

DASHBOARD = Dashboard(
    name=NAME,
    description="Listings of the same property on several sites: pairs per site pair, matching rule,"
    " confidence, ambiguous listings, and the matched pairs side by side.",
    filters=[
        Filter("property_type", "Property type", "property_type", values=PROPERTY_TYPES),
        Filter("rule", "Rule", "rule", values=RULES, multi=True),
        Filter("site_pair", "Site pair", "site_pair", values=SITE_PAIRS, multi=True),
    ],
    layout=rows(
        [(PROPERTIES, 6, 3), (PAIR_COUNT, 6, 3), (TRIPLES, 6, 3), (AMBIGUOUS, 6, 3)],
        [(NOTE, 12, 11), Stack(12, ((BY_SITE_PAIR, 6), (MATRIX, 5)))],
        [(BY_RULE, 24, 5)],
        [(CONFIDENCE, 8, 7), (LEFT_ALONE, 10, 7), (BY_LISTING_COUNT, 6, 7)],
        [(PAIR_TABLE, 24, 16)],
    ),
)
