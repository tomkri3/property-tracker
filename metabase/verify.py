"""Verify the provisioned Metabase content: run every card and report its status.

Run on the host:      python -I metabase/verify.py      (reads ../.env, uses 127.0.0.1)
or in the container:  docker compose --profile tools run --rm metabase-provision \
                          python -u /metabase/verify.py

Per card of metabase/dashboards (plus any other card in the collection):
  completed     the query ran (row count shown)
  failed        the query failed, or the card is missing although its view exists
  pending-view  the card needs a view that does not exist yet (v_interest_listings, v_watchlist)
It also runs the "Explore listings" dashboard through its filters (max price 7,000,000 per
property type; houses with the top-floor filter set, which must pass unchanged; the heating,
insulation, reconstructed and energy-class filters; disposition, min price, price on request and
place together), the map card included: every filter is wired to it, its lat/lon columns are
typed as coordinates, every pin has lat/lon and there are as many pins as the count card's
"Map pins" (or the row limit). It checks every dashboard exists.

Phase 2 (P2-MB): every card of every dashboard runs once more through its dashboard (so the
filter mappings are checked too), and the property dashboards run through their filters with
consistency checks that hold for any data: the pairs per site pair add up to the pair table, the
Rule = CITY_AREA and site-pair filters give the same counts in every card, the interest-property
table has as many rows as the count card says, the relist cards show their empty state while there
are no relists. The key numbers (properties, pairs per site pair, triples, ambiguous, relists,
sales) are printed. Exit code 1 only if something failed.

Phase 4 (plots, LAND): every dashboard's type filter offers every type of spec.PROPERTY_TYPES, and
the land cards agree: active building plots = the plots per district = the LAND rows of the
by-type table, the reporting views have plots, Explore with type LAND lists only plots with their
kind. "My interest: building plots ≤ 2M" may be empty until the interest views include plots
(feature/land-use); while it is, the check says so and passes. When it has rows, they are building
plots (or unknown kind), within the LAND profile's max price, no more than the LAND interest
listings.
"""

from __future__ import annotations

import sys
from pathlib import Path

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))

import dashboards  # noqa: E402
import mbapi  # noqa: E402
from mbapi import ApiError, Metabase, log  # noqa: E402
from dashboards import (  # noqa: E402
    duplicates,
    explore,
    interest,
    listing_map,
    market,
    properties,
    relists,
    removed,
    sold,
)
from spec import PROPERTY_TYPES  # noqa: E402

# A native query answers at most this many rows through the API (as in the UI).
ROW_LIMIT = 2000


class DashboardRunner:
    """Runs a dashboard's cards through the dashboard, with filter values, as the UI does."""

    def __init__(self, mb: Metabase, dash_id: int, card_ids: dict[str, int]):
        self.mb = mb
        self.dash_id = dash_id
        self.card_ids = card_ids
        dash = mb.get(f"/api/dashboard/{dash_id}")
        self.dashcards = {dc["card_id"]: dc["id"] for dc in dash.get("dashcards", [])
                          if dc.get("card_id")}

    def run(self, card, params: list[dict] | None = None, **filters) -> dict:
        """filters: tag name -> list of values (each a text variable on these dashboards);
        params: ready parameter dicts (a field filter needs param(..., kind="dimension"))."""
        card_id = self.card_ids[card.name]
        path = (f"/api/dashboard/{self.dash_id}/dashcard/{self.dashcards[card_id]}"
                f"/card/{card_id}/query")
        params = (params or []) + [param(name, values) for name, values in filters.items()]
        result = self.mb.post(path, {"parameters": params})
        if result.get("status") != "completed":
            raise RuntimeError(f"{card.name} {params or ''}: {result.get('error')}")
        return result

    def rows(self, card, **filters) -> list[list]:
        return self.run(card, **filters)["data"]["rows"]

    def records(self, card, params: list[dict] | None = None, **filters) -> list[dict]:
        """The rows as dicts keyed by column name (the SQL alias), so checks survive new columns."""
        data = self.run(card, params, **filters)["data"]
        names = [c["name"] for c in data["cols"]]
        return [dict(zip(names, row)) for row in data["rows"]]

    def scalar(self, card, **filters):
        return self.rows(card, **filters)[0][0]

    def row_count(self, card, **filters) -> int:
        return self.run(card, **filters)["row_count"]


def check(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


def run_all_dashcards(mb: Metabase, dash_items: dict[str, int]) -> tuple[int, list[str]]:
    """Every question of every spec dashboard, through the dashboard with no filter set."""
    ran, failed = 0, []
    for dashboard in dashboards.ALL:
        if dashboard.name not in dash_items:
            continue
        dash = mb.get(f"/api/dashboard/{dash_items[dashboard.name]}")
        for dc in dash.get("dashcards", []):
            if not dc.get("card_id"):
                continue
            path = (f"/api/dashboard/{dash['id']}/dashcard/{dc['id']}/card/{dc['card_id']}"
                    "/query")
            try:
                result = mb.post(path, {"parameters": []})
                status = result.get("status")
                error = result.get("error")
            except ApiError as e:
                status, error = "failed", str(e)[:300]
            ran += 1
            if status != "completed":
                failed.append(f"{dashboard.name} / card {dc['card_id']}: {str(error)[:300]}")
    return ran, failed


def duplicates_checks(r: DashboardRunner) -> list[str]:
    """Cross-checks between cards only: the counts change with every crawl and matching change."""
    lines = []
    props = r.scalar(duplicates.PROPERTIES)
    pairs = r.scalar(duplicates.PAIR_COUNT)
    triples = r.scalar(duplicates.TRIPLES)
    ambiguous = r.scalar(duplicates.AMBIGUOUS)
    by_pair = {row["Site pair"]: row["Pairs"] for row in r.records(duplicates.BY_SITE_PAIR)}
    table_rows = r.row_count(duplicates.PAIR_TABLE)
    lines.append(f"{props} properties, {pairs} cross-site pairs, {triples} with 3+ listings,"
                 f" {ambiguous} ambiguous")
    lines.append("pairs by site pair: " + ", ".join(f"{k} {v}" for k, v in by_pair.items()))
    if table_rows < ROW_LIMIT:
        check(table_rows == sum(by_pair.values()),
              f"pair table has {table_rows} rows, the site pairs add up to {sum(by_pair.values())}")
    by_rule = {row["Rule"]: row["Links"] for row in r.records(duplicates.BY_RULE)}
    lines.append("links by rule: " + ", ".join(f"{k} {v}" for k, v in by_rule.items()))
    # The weakest rule through the Rule filter: every card that takes it must agree.
    city = by_rule.get("CITY_AREA", 0)
    city_rows = r.row_count(duplicates.PAIR_TABLE, rule=["CITY_AREA"])
    city_pairs = sum(row["Pairs"] for row in r.records(duplicates.BY_SITE_PAIR, rule=["CITY_AREA"]))
    check(city_rows == city == city_pairs,
          f"Rule = CITY_AREA: table {city_rows}, matches by rule {city}, site pairs {city_pairs}")
    lines.append(f"Rule = CITY_AREA: {city_rows} pairs in the table (= matches by rule,"
                 " = pairs by site pair)")
    if by_pair:
        top, n = next(iter(by_pair.items()))
        got = r.row_count(duplicates.PAIR_TABLE, site_pair=[top])
        check(got == n, f"Site pair = {top}: table {got}, pairs by site pair {n}")
        lines.append(f"Site pair = {top}: {got} pairs in the table (= pairs by site pair)")
    per_type = {t: r.scalar(duplicates.PROPERTIES, property_type=[t]) for t in PROPERTY_TYPES}
    lines.append("Property type: " + " + ".join(f"{n} {t}" for t, n in per_type.items())
                 + f" of {props} properties")
    return lines


def properties_checks(r: DashboardRunner) -> list[str]:
    lines = []
    for ptype in PROPERTY_TYPES:
        count = r.scalar(properties.INTEREST_PROPERTIES, property_type=[ptype])
        listings = r.scalar(properties.INTEREST_LISTINGS, property_type=[ptype])
        table_rows = r.row_count(properties.INTEREST_TABLE, property_type=[ptype])
        if count < ROW_LIMIT:
            check(table_rows == count,
                  f"{ptype}: interest table {table_rows} rows, count card {count}")
        lines.append(f"{ptype:5} interest set: {count} properties ({listings} listings);"
                     f" table shows {table_rows} rows")
    def rows(n: int) -> str:
        return f"{n} (the row limit)" if n >= ROW_LIMIT else str(n)

    several = r.row_count(properties.INTEREST_TABLE, sites=["several sites"])
    one = r.row_count(properties.INTEREST_TABLE, sites=["one site"])
    lines.append(f"Listed on several sites: {rows(several)} interest properties; one site:"
                 f" {rows(one)}")
    idnes = r.row_count(properties.INTEREST_TABLE, source=["idnes"])
    lines.append(f"Source = idnes: {rows(idnes)} interest properties")
    lines.extend(bargain_checks(r))
    return lines


def bargain_checks(r: DashboardRunner) -> list[str]:
    """Phase 3: the bargain cards agree with each other and with the thresholds' meaning."""
    lines = []
    total = r.scalar(properties.BARGAIN_COUNT)
    interest = r.scalar(properties.BARGAIN_COUNT, scope=["my interest"])
    check(interest <= total, f"bargains: {interest} in my interest, {total} in all")
    table = r.records(properties.BARGAINS)
    if total < ROW_LIMIT:
        check(len(table) == total, f"bargains: table {len(table)} rows, count card {total}")
    mine = r.records(properties.BARGAINS, scope=["my interest"])
    check(all(row["In interest set"] for row in mine), "bargains: 'my interest' shows others")
    check(len(mine) == interest, f"bargains: my interest table {len(mine)} rows, count {interest}")
    kinds: dict[str, int] = {}
    check(all(not row["Red flags"] for row in table), "bargains: a flagged row by default")
    shown = r.scalar(properties.BARGAIN_COUNT, flagged=["show"])
    check(shown >= total, f"bargains: {shown} with flagged shown, {total} by default")
    for row in table:
        kinds[row["Kind"]] = kinds.get(row["Kind"], 0) + 1
        below, cut = row["Below median %"], row["Price cut %"]
        check(below is not None or cut is not None, "bargains: a row with neither reason")
        check(below is None or (row["Comparables"] >= 1 and row["Compared within"]
                                in ("town", "district")),
              f"bargains: property {row['property_id']} has a median without comparables")
    for ptype in PROPERTY_TYPES:
        count = r.scalar(properties.BARGAIN_COUNT, property_type=[ptype])
        rows = r.records(properties.BARGAINS, property_type=[ptype])
        check(all(row["Type"] == ptype for row in rows), f"bargains: type {ptype} shows others")
        classes = sorted({row["Compared as"] for row in rows if row["Compared as"]})
        lines.append(f"{ptype:5} bargains: {count}"
                     + (f" (compared as {', '.join(classes)})" if classes else ""))
    lines.append(f"bargains: {total} ({interest} in the interest set; {shown - total} more with"
                 " red flags); kinds: "
                 + (", ".join(f"{k} {v}" for k, v in sorted(kinds.items())) or "none"))
    return lines


def schedule_checks(mb: Metabase) -> tuple[list[str], int]:
    """The owner's rule: nothing more often than once a day. No sample database (it syncs hourly),
    and the Tracker connection's sync and scan daily."""
    lines, failed = [], 0
    for db in mbapi.items(mb.get("/api/database")):
        if db.get("is_sample"):
            lines.append(f"failed: the sample database {db.get('name')!r} (id {db['id']}) is still"
                         " there; run provision.py")
            failed += 1
            continue
        schedules = mb.get(f"/api/database/{db['id']}").get("schedules") or {}
        for job in ("metadata_sync", "cache_field_values"):
            got = schedules.get(job) or {}
            state = f"{got.get('schedule_type')} at {got.get('schedule_hour')}"
            if got.get("schedule_type") != "daily":
                lines.append(f"failed: {db.get('name')!r} {job} runs {state}, not daily")
                failed += 1
            else:
                lines.append(f"{db.get('name')!r} {job}: daily at {got.get('schedule_hour')}:00")
    if not failed:
        lines.append("no sample database")
    return lines, failed


def relists_checks(r: DashboardRunner) -> list[str]:
    count = r.scalar(relists.COUNT)
    rows = r.records(relists.LISTINGS)
    lines = []
    if count == 0:
        check(len(rows) == 1 and str(rows[0].get("Removed on") or "").startswith("No relists"),
              f"0 relists, but the relist table shows {len(rows)} rows without the empty state")
        lines.append("0 relists: the table shows its 'No relists yet' row, the other cards zeros")
    else:
        check(len(rows) == count, f"{count} relists, the relist table shows {len(rows)} rows")
        lines.append(f"{count} relists, {len(rows)} rows in the relist table")
    for row in r.records(relists.BY_SOURCE):
        if row["Site"] == "All":
            lines.append(f"all sites: {row['Removals while tracked']} removals while tracked,"
                         f" relisted {row['Relisted (k of N)']}, probably sold"
                         f" {row['Probably sold']}, still listed elsewhere"
                         f" {row['Still listed elsewhere']}")
    return lines


def removed_checks(r: DashboardRunner) -> list[str]:
    """Probably sold vs still listed elsewhere (reviews R1 #4, #5) on the Removed dashboard."""
    lines = []
    listings = r.records(removed.LISTINGS)
    outcomes: dict[str, int] = {}
    for row in listings:
        outcomes[row["Outcome"]] = outcomes.get(row["Outcome"], 0) + 1
    lines.append("removed listings by outcome: "
                 + ", ".join(f"{k} {v}" for k, v in sorted(outcomes.items())))
    by_district = r.records(removed.BY_DISTRICT)
    probably = sum(row["Probably sold"] for row in by_district)
    if len(listings) < ROW_LIMIT:
        check(probably == outcomes.get("probably sold", 0),
              f"probably sold: {probably} in the district table,"
              f" {outcomes.get('probably sold', 0)} in the listings table")
    elsewhere = sum(row["Still listed elsewhere"] for row in by_district)
    lines.append(f"district table: {probably} probably sold, {elsewhere} still listed elsewhere"
                 " (= the listings table)")
    for row in r.records(removed.PROPERTIES):
        lines.append(f"properties: {row['Outcome']}: {row['Properties']}"
                     f" ({row['Listings']} listings, {row['Relisted (info)']} relisted)")
    return lines


def sold_checks(r: DashboardRunner) -> list[str]:
    lines = []
    for row in r.records(sold.BY_SOURCE):
        parts = (row["Probably sold"], row["Still listed elsewhere"], row["Sold badge"])
        check(row["Left the market while tracked"] == sum(parts),
              f"{row['Site']}: left the market {row['Left the market while tracked']}, but probably"
              f" sold + still listed elsewhere + sold badge = {sum(parts)}")
        lines.append(f"{row['Site']}: {row['Listings']} listings,"
                     f" {row['Left the market while tracked']} left the market while tracked"
                     f" ({parts[0]} probably sold, {parts[1]} still listed elsewhere,"
                     f" {parts[2]} sold badge; {row['Relisted (info)']} relisted),"
                     f" sold before tracking {row['Sold before tracking (apart)']}")
    for row in r.records(sold.AFTER_SALE):
        lines.append(f"RE/MAX sales {row['RE/MAX sale']}: {row['Sold RE/MAX listings']} sold"
                     f" listings, {row['… also on other sites']} also on other sites"
                     f" ({row['Other listings']} listings there, {row['Still for sale']} still"
                     " for sale)")
    return lines


def run_card(mb: Metabase, card_id: int) -> tuple[str, str]:
    try:
        result = mb.post(f"/api/card/{card_id}/query", {"ignore_cache": True})
    except ApiError as e:
        return "failed", str(e)[:300]
    status = result.get("status")
    if status == "completed":
        return "completed", f"{result.get('row_count', 0)} rows"
    return "failed", str(result.get("error") or status)[:300]


def param(name: str, value: list, *, kind: str = "variable", type_: str = "string/=") -> dict:
    return {"id": name, "type": type_, "value": value,
            "target": [kind, ["template-tag", name]]}


def explore_map_wiring(mb: Metabase, dash: dict, card_ids: dict[str, int]) -> str:
    """The Explore map takes every filter of the dashboard, and Metabase knows its lat/lon columns
    as coordinates (inferred from the names when the card is saved)."""
    card_id = card_ids[explore.MAP.name]
    dashcard = next(dc for dc in dash.get("dashcards", []) if dc.get("card_id") == card_id)
    wired = {m.get("parameter_id") for m in dashcard.get("parameter_mappings") or []}
    unwired = [f.id for f in explore.DASHBOARD.filters if f.id not in wired]
    check(not unwired, f"map: dashboard filters not wired to the map: {unwired}")
    types = {c.get("name"): c.get("semantic_type")
             for c in mb.get(f"/api/card/{card_id}").get("result_metadata") or []}
    check(types.get("lat") == "type/Latitude" and types.get("lon") == "type/Longitude",
          f"map: lat/lon are {types.get('lat')}/{types.get('lon')}, not type/Latitude/Longitude")
    settings = dashcard.get("card", {}).get("visualization_settings") or {}
    check(settings.get("map.type") == "pin", f"map: map.type is {settings.get('map.type')}")
    return (f"map: all {len(explore.DASHBOARD.filters)} filters wired, lat/lon are"
            " type/Latitude and type/Longitude")


def explore_counts(mb: Metabase, dash_id: int, card_ids: dict[str, int]) -> list[str]:
    """Runs the Explore cards through the dashboard with its filters set, as the UI does. The map
    runs through the same filters: every pin has lat/lon, and it has one pin per property with
    GPS, as many as the count card's Map pins (or the row limit)."""
    dash = mb.get(f"/api/dashboard/{dash_id}")
    dashcards = {dc["card_id"]: dc["id"] for dc in dash.get("dashcards", []) if dc.get("card_id")}

    def run(params: list[dict]) -> tuple[dict[str, list], int, int]:
        """The count card's rows by type (key All for the total), the table's row count and the
        number of pins on the map."""
        results = {}
        for card in (explore.COUNTS, explore.LISTINGS, explore.MAP):
            card_id = card_ids[card.name]
            path = f"/api/dashboard/{dash_id}/dashcard/{dashcards[card_id]}/card/{card_id}/query"
            result = mb.post(path, {"parameters": params})
            if result.get("status") != "completed":
                raise RuntimeError(f"{card.name}: {result.get('error')}")
            results[card.name] = result
        counts = results[explore.COUNTS.name]["data"]
        rows = counts["rows"]
        by_type = {r[0]: r for r in rows}
        table_rows = results[explore.LISTINGS.name]["row_count"]
        label = ", ".join(f"{p['id']}={p['value']}" for p in params)
        pins = results[explore.MAP.name]["data"]
        names = [c["name"] for c in pins["cols"]]
        lat, lon = names.index("lat"), names.index("lon")
        check(all(r[lat] is not None and r[lon] is not None for r in pins["rows"]),
              f"map ({label}): a pin without lat/lon")
        pins_col = [c["name"] for c in counts["cols"]].index("Map pins")
        expected = by_type["All"][pins_col] if "All" in by_type else 0
        check(len(pins["rows"]) == min(expected, ROW_LIMIT),
              f"map ({label}): {len(pins['rows'])} pins, the count card says {expected} map pins")
        check(len(pins["rows"]) <= listings(by_type, "All"),
              f"map ({label}): {len(pins['rows'])} pins for {listings(by_type, 'All')} listings")
        return by_type, table_rows, len(pins["rows"])

    def listings(by_type: dict[str, list], key: str) -> int:
        return by_type[key][1] if key in by_type else 0

    def shown(pins: int) -> str:
        return f"{pins} pins (the row limit)" if pins >= ROW_LIMIT else f"{pins} pins"

    lines = [explore_map_wiring(mb, dash, card_ids)]
    max_price = param("max_price", [7000000], type_="number/=")
    houses_total = 0
    for ptype in PROPERTY_TYPES:
        by_type, table_rows, pins = run([param("property_type", [ptype], kind="dimension"),
                                         max_price])
        check(set(by_type) <= {ptype, "All"}, f"type {ptype}: the count card shows {set(by_type)}")
        total = by_type.get(ptype, [ptype, 0, 0, 0])
        houses_total = total[1] if ptype == "HOUSE" else houses_total
        lines.append(
            f"{ptype:5} <= 7,000,000 CZK: {total[1]} listings ({total[2]} priced,"
            f" {total[3]} on request); table shows {table_rows} rows, map {shown(pins)}"
        )
    _, table_rows, pins = run([max_price])
    lines.append(f"all types <= 7,000,000 CZK (the default): table shows {table_rows} rows,"
                 f" map {shown(pins)}")

    # Top floor filters flats only: houses must pass through unchanged.
    for floor in ("YES", "NO"):
        by_type, _, pins = run([param("property_type", ["HOUSE"], kind="dimension"), max_price,
                                param("top_floor", [floor])])
        houses = listings(by_type, "HOUSE")
        if houses != houses_total:
            raise RuntimeError(f"HOUSE + top floor {floor}: {houses} listings, expected"
                               f" {houses_total} (houses must pass the top-floor filter)")
        lines.append(f"HOUSE <= 7,000,000 CZK + top floor {floor}: {houses} listings (unchanged),"
                     f" map {shown(pins)}")

    # The building-feature filters (heating and energy class with several values), then the
    # remaining ones together: disposition, min price, price on request and place.
    checks = [
        ("heating GAS or SOLID_FUEL", [param("heating", ["GAS", "SOLID_FUEL"])]),
        ("heating CENTRAL", [param("heating", ["CENTRAL"])]),
        ("insulation YES", [param("insulation", ["YES"])]),
        ("reconstructed YES", [param("reconstructed", ["YES"])]),
        ("energy class A or B", [param("energy_class", ["A", "B"], kind="dimension")]),
        ("disposition 2+kk or 3+1, >= 2,000,000 CZK, priced, place ostrava",
         [param("disposition", ["2+kk", "3+1"], kind="dimension"),
          param("min_price", [2000000], type_="number/="),
          param("price_on_request", ["no"]), param("place", ["ostrava"])]),
    ]
    for label, params in checks:
        by_type, table_rows, pins = run([max_price, *params])
        per_type = ", ".join(f"{t} {listings(by_type, t)}" for t in PROPERTY_TYPES)
        lines.append(f"<= 7,000,000 CZK + {label}: {listings(by_type, 'All')} listings"
                     f" ({per_type}); table shows {table_rows} rows, map {shown(pins)}")
    return lines


def type_filter_checks(mb: Metabase, dash_items: dict[str, int]) -> list[str]:
    """Every dashboard's Property type filter offers every type of spec.PROPERTY_TYPES."""
    checked = []
    for dashboard in dashboards.ALL:
        if dashboard.name not in dash_items or not any(
                f.tag == "property_type" for f in dashboard.filters):
            continue
        params = mb.get(f"/api/dashboard/{dash_items[dashboard.name]}").get("parameters") or []
        param_ = next((p for p in params if p.get("slug") == "property_type"
                       or p.get("id") == "property_type"), None)
        check(param_ is not None, f"{dashboard.name}: no Property type filter")
        values = (param_.get("values_source_config") or {}).get("values") or []
        missing = [t for t in PROPERTY_TYPES if t not in values]
        check(not missing, f"{dashboard.name}: the type filter lacks {missing}")
        checked.append(dashboard.name)
    return [f"type filter offers {', '.join(PROPERTY_TYPES)} on {len(checked)} dashboards"]


def land_checks(mb: Metabase, dash_items: dict[str, int], card_ids: dict[str, int]) -> list[str]:
    """Plots (LAND): the market cards agree with each other, the reporting views have plots,
    Explore with type LAND lists plots only, and the interest plot card holds building plots of
    the interest set (it may be empty until the interest views include plots)."""
    lines = []
    m = DashboardRunner(mb, dash_items[market.NAME], card_ids)
    active = m.scalar(market.ACTIVE_PLOTS)
    check(active > 0, "Market: no active building plots in v_rpt_listings")
    by_district = m.records(market.PLOTS_BY_DISTRICT)
    in_districts = sum(row["Listings"] for row in by_district)
    check(in_districts == active,
          f"building plots: {active} active, {in_districts} in the district table")
    by_source = [row for row in m.records(market.BY_TYPE) if row["Type"] == "LAND"]
    in_sources = sum(row["Active"] for row in by_source)
    check(in_sources == active,
          f"building plots: {active} active, {in_sources} in the by-type-and-source table")
    explicit = sum(row["Building plot"] for row in by_district)
    lines.append(f"{active} active building plots ({explicit} say so, {active - explicit} kind"
                 " unknown) = the district table = the LAND rows by source: "
                 + ", ".join(f"{row['Source']} {row['Active']} (median {row['Median CZK/m²']}"
                             " CZK/m²)" for row in by_source))
    chart = {row["District"]: row["Median CZK/m²"]
             for row in m.records(market.PLOTS_BY_DISTRICT_CHART)}
    lines.append("median CZK/m² of plot area by district: "
                 + ", ".join(f"{k} {v}" for k, v in chart.items()))
    land = [param("property_type", ["LAND"], kind="dimension")]
    pins = DashboardRunner(mb, dash_items[listing_map.NAME], card_ids).records(
        listing_map.PINS, land)
    check(pins and all(row["Type"] == "LAND" for row in pins),
          f"Map with type LAND: {len(pins)} pins, or other types among them")
    lines.append(f"v_rpt_listing_points: {len(pins)} plots with GPS on the Map dashboard")

    rows = DashboardRunner(mb, dash_items[explore.NAME], card_ids).records(
        explore.LISTINGS, land)
    check(rows, "Explore with type LAND: no rows")
    check(all(row["Type"] == "LAND" for row in rows), "Explore with type LAND shows other types")
    kinds: dict[str, int] = {}
    for row in rows:
        kinds[row["Kind"]] = kinds.get(row["Kind"], 0) + 1
    check(set(kinds) <= {"building plot", "unknown", "other"}, f"Explore LAND kinds: {kinds}")
    priced = [row for row in rows if row["Price (CZK)"] and row["Land m²"]]
    check(all(row["CZK/m²"] is not None for row in priced),
          "Explore LAND: a priced plot with an area has no CZK/m²")
    lines.append(f"Explore table with type LAND (default max price): {len(rows)} rows"
                 + (" (the row limit)" if len(rows) >= ROW_LIMIT else "") + "; kinds "
                 + ", ".join(f"{k} {v}" for k, v in sorted(kinds.items())))

    i = DashboardRunner(mb, dash_items[interest.NAME], card_ids)
    plots = i.records(interest.PLOTS)
    land_listings = sum(row["Listings"] for row in i.records(interest.BY_TYPE)
                        if row["Type"] == "LAND")
    if not plots:
        lines.append(f"'{interest.PLOTS.name}': 0 rows ({land_listings} LAND interest listings;"
                     " empty until the interest views include plots, feature/land-use)")
        return lines
    profile = [row for row in i.records(interest.PROFILE) if row["Type"] == "LAND"]
    max_price = profile[0]["Max price (CZK)"] if profile else None
    check(all(row["Kind"] in ("building plot", "unknown") for row in plots),
          "interest plots: a plot of another kind")
    check(max_price is None or all(row["Price (CZK)"] is None or row["Price (CZK)"] <= max_price
                                   for row in plots),
          f"interest plots: a price above the LAND profile's {max_price}")
    if land_listings < ROW_LIMIT:
        check(len(plots) <= land_listings,
              f"interest plots: {len(plots)} rows, {land_listings} LAND interest listings")
    lines.append(f"'{interest.PLOTS.name}': {len(plots)} building plots of {land_listings} LAND"
                 f" interest listings (max price {max_price})")
    return lines


def main() -> int:
    s = mbapi.load_settings()
    mbapi.require(s, "MB_ADMIN_PASSWORD")
    mb = Metabase(s["MB_URL"])
    mb.wait_healthy(timeout=120)
    mb.login(s["MB_ADMIN_EMAIL"], s["MB_ADMIN_PASSWORD"])

    coll = mbapi.find_collection(mb)
    db = mbapi.find_database(mb)
    if coll is None or db is None:
        log("FAILED: collection or database missing; run provision.py first")
        return 1
    in_collection = {c["name"]: c["id"] for c in mbapi.collection_items(mb, coll["id"], "card")}
    view_present: dict[str, bool] = {}

    results: list[tuple[str, str, str]] = []
    spec_names = set()
    for card in dashboards.all_cards():
        spec_names.add(card.name)
        if card.requires:
            if card.requires not in view_present:
                view_present[card.requires] = mbapi.relation_exists(mb, db["id"], card.requires)
            if not view_present[card.requires]:
                results.append((card.name, "pending-view", f"{card.requires} does not exist yet"))
                continue
        if card.name not in in_collection:
            results.append((card.name, "failed", "card missing: re-run provision.py"))
            continue
        status, detail = run_card(mb, in_collection[card.name])
        results.append((card.name, status, detail))
    for name, card_id in sorted(in_collection.items()):
        if name not in spec_names:
            status, detail = run_card(mb, card_id)
            results.append((name, status, f"{detail} (not in the spec)"))

    width = max(len(n) for n, _, _ in results)
    for name, status, detail in results:
        log(f"{name:<{width}}  {status:<12}  {detail}")

    dash_items = {d["name"]: d["id"] for d in mbapi.collection_items(mb, coll["id"], "dashboard")}
    missing_dash = [d.name for d in dashboards.ALL if d.name not in dash_items]
    for name in missing_dash:
        log(f"dashboard {name!r}: failed (missing)")

    explore_failed = False
    if explore.NAME in dash_items:
        try:
            for line in explore_counts(mb, dash_items[explore.NAME], in_collection):
                log(f"Explore listings filter check: {line}")
        except (ApiError, RuntimeError, KeyError, ValueError, StopIteration) as e:
            log(f"Explore listings filter check: failed ({e})")
            explore_failed = True

    # Phase 4: the type filters and the plot (LAND) cards.
    land_failed = False
    try:
        for line in type_filter_checks(mb, dash_items):
            log(f"LAND check: {line}")
        if all(name in dash_items
               for name in (market.NAME, explore.NAME, interest.NAME, listing_map.NAME)):
            for line in land_checks(mb, dash_items, in_collection):
                log(f"LAND check: {line}")
    except (ApiError, RuntimeError, KeyError, IndexError, StopIteration) as e:
        log(f"LAND check: failed ({mbapi.redact(str(e))})")
        land_failed = True

    # Phase 2: every card through its dashboard, then the property dashboards' filters.
    ran, dash_failed = run_all_dashcards(mb, dash_items)
    for line in dash_failed:
        log(f"dashboard card: failed ({line})")
    log(f"dashboard cards: {ran} run through their dashboards, {len(dash_failed)} failed")
    checks_failed = 0
    for module, checker in ((duplicates, duplicates_checks), (properties, properties_checks),
                            (removed, removed_checks), (relists, relists_checks),
                            (sold, sold_checks)):
        if module.NAME not in dash_items:
            continue
        try:
            runner = DashboardRunner(mb, dash_items[module.NAME], in_collection)
            for line in checker(runner):
                log(f"{module.NAME} check: {line}")
        except (ApiError, RuntimeError, KeyError, IndexError, StopIteration) as e:
            log(f"{module.NAME} check: failed ({mbapi.redact(str(e))})")
            checks_failed += 1
    schedule_lines, schedule_failed = schedule_checks(mb)
    for line in schedule_lines:
        log(f"schedule check: {line}")
    checks_failed += schedule_failed

    tally = {k: sum(1 for _, s, _ in results if s == k)
             for k in ("completed", "failed", "pending-view")}
    log(f"\n{len(results)} cards: {tally['completed']} completed, {tally['failed']} failed,"
        f" {tally['pending-view']} pending-view; {len(dash_items)} dashboards;"
        f" {ran} dashboard cards, {len(dash_failed)} failed;"
        f" {checks_failed + land_failed} checks failed")
    failed = (tally["failed"] or missing_dash or explore_failed or dash_failed or checks_failed
              or land_failed)
    return 1 if failed else 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ApiError, RuntimeError, OSError) as e:
        print(f"ERROR: {mbapi.redact(str(e))}", file=sys.stderr)
        sys.exit(1)
