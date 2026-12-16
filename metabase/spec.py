"""Declarative model of the dashboards: cards (native SQL), text cards, filters and layout.

The dashboards themselves live in metabase/dashboards/*.py; provision.py turns them into Metabase
cards and dashboards, verify.py runs every card. Names are the identity: a card or dashboard is
found by its name in the "Property Tracker" collection and updated in place.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field

# Czech (and Slovak) letters with diacritics and their plain forms; v_rpt_listings.search_text
# uses the same pair, so a search for "frydek" finds "Frýdek".
ACCENTED = "ÁÄČĎÉĚËÍĹĽŇÓÖÔŔŘŠŤÚŮÜÝŽáäčďéěëíĺľňóöôŕřšťúůüýž"
PLAIN = "AACDEEEILLNOOORRSTUUUYZaacdeeeillnooorrstuuuyz"
assert len(ACCENTED) == len(PLAIN)

GRID_WIDTH = 24  # Metabase dashboards are 24 columns wide

# The web UI's base URL (WEB_BASE_URL, mbapi.load_settings). provision.py replaces this token in
# card settings and text cards, so no address is written into the repository.
WEB_BASE_URL = "%WEB_BASE_URL%"

# The crawled sources, in the order the property cards show their listing links.
SOURCES = ("idnes", "bezrealitky", "remax", "bazos")

# The crawled property types (listing.property_type), as every dashboard's type filter offers
# them. LAND = plots (phase 4, docs/CONTRACTS.md §5.8): the plot area is land_area_m2 (usable
# area, disposition and floors are null, so is v_rpt_listings.price_per_m2) and the plot kind is
# property_subtype: 'stavebni' a building plot, 'ostatni' clearly another kind, null not told.
PROPERTY_TYPES = ("FLAT", "HOUSE", "LAND")


def sql_list(values) -> str:
    """An SQL in-list: ('FLAT', 'HOUSE', 'LAND')."""
    return "(" + ", ".join(f"'{v}'" for v in values) + ")"


def _col(alias: str, column: str) -> str:
    return f"{alias}.{column}" if alias else column


def building_plot(alias: str = "") -> str:
    """SQL condition: a building plot, i.e. a LAND listing that is not clearly another kind
    (subtype 'stavebni' or not told), as the LAND interest profile counts them."""
    return (f"({_col(alias, 'property_type')} = 'LAND'"
            f" and {_col(alias, 'property_subtype')} is distinct from 'ostatni')")


def no_other_plots(alias: str = "") -> str:
    """SQL condition: every flat and house, and of the plots the building plots only."""
    return (f"({_col(alias, 'property_type')} <> 'LAND'"
            f" or {_col(alias, 'property_subtype')} is distinct from 'ostatni')")


def plot_price_per_m2(alias: str = "", price: str = "price_czk") -> str:
    """SQL expression: the asking price per m² of plot area of a LAND row, else null."""
    price, land = _col(alias, price), _col(alias, "land_area_m2")
    return (f"case when {_col(alias, 'property_type')} = 'LAND' and {price} is not null"
            f" and {land} > 0 then round({price} / {land}) end")


def usable_price_per_m2(alias: str = "", per_m2: str = "price_per_m2") -> str:
    """SQL expression: the view's `per_m2` column (CZK per m² of usable area) for flats and
    houses, null for plots. Use it where plots must stay out (a median over every type): the
    reporting views leave the column null for plots, but an interest or watchlist view may fill
    it with the price per m² of plot area."""
    return f"case when {_col(alias, 'property_type')} <> 'LAND' then {_col(alias, per_m2)} end"


def m2_price(alias: str = "", price: str = "price_czk", per_m2: str = "price_per_m2") -> str:
    """SQL expression: CZK per m², of usable area for flats and houses (the view's `per_m2`
    column) and of plot area for plots. The two are not comparable: a median over both needs a
    type group or filter."""
    return (f"case when {_col(alias, 'property_type')} = 'LAND'"
            f" then {plot_price_per_m2(alias, price)} else {_col(alias, per_m2)} end")


def m2_order(alias: str = "", price: str = "price_czk", per_m2: str = "price_per_m2") -> str:
    """SQL order terms: cheapest per m² first, flats and houses before plots (usable-area and
    plot-area prices never interleave)."""
    return (f"{usable_price_per_m2(alias, per_m2)} asc nulls last,"
            f" {plot_price_per_m2(alias, price)} asc nulls last")


def kind(alias: str = "") -> str:
    """SQL expression: the readable kind; plots: building plot / other / unknown, houses the
    site's own subtype (e.g. Chata nebo chalupa), flats null."""
    subtype = _col(alias, "property_subtype")
    return (f"case when {_col(alias, 'property_type')} = 'LAND'"
            f" then case {subtype} when 'stavebni' then 'building plot'"
            f" when 'ostatni' then 'other' else 'unknown' end"
            f" else {subtype} end")


def still_listed_elsewhere(alias: str, id_column: str = "id") -> str:
    """SQL condition: another listing of the same property is still on the market (ACTIVE or
    MISSING). A listing without a property counts as alone. Listing-level on purpose, so it needs
    no view column (review R1 #5: a removal of a property still listed on another site is not a
    sale)."""
    return (
        f"exists (select 1 from listing sib where sib.property_id = {alias}.property_id"
        f" and sib.id <> {alias}.{id_column} and sib.status in ('ACTIVE', 'MISSING'))"
    )


def removal_outcome(alias: str, id_column: str = "id") -> str:
    """SQL expression: what a REMOVED / SOLD_CONFIRMED listing's removal means. Probably sold =
    removed, the property is not listed anywhere else, not gone before tracking; being relisted is
    information only (review R1 #4): a relist that is still online makes it "still listed
    elsewhere"."""
    return f"""case when {alias}.status = 'SOLD_CONFIRMED' then 'sold (RE/MAX badge)'
       when {still_listed_elsewhere(alias, id_column)} then 'still listed elsewhere'
       when {alias}.sold_before_tracking then 'gone before tracking'
       else 'probably sold' end"""

# The building features (FEAT, V3) as readable table columns, for a select list. v_rpt_listings,
# v_interest_listings and v_watchlist name them alike. A blank cell means no listing page was read
# yet; UNKNOWN means the page said nothing.
HEATING_VALUES = (
    "GAS", "ELECTRIC", "HEAT_PUMP", "SOLID_FUEL", "DISTRICT", "SOLAR", "CENTRAL", "OTHER",
)
YES_NO_UNKNOWN = ("YES", "NO", "UNKNOWN")
ENERGY_CLASSES = ("A", "B", "C", "D", "E", "F", "G")
FEATURE_COLUMNS = """\
  lower(replace(array_to_string(heating, ', '), '_', ' '))      as "Heating",
  insulation                                                    as "Insulation",
  case when reconstructed = 'YES' and reconstruction_year is not null
       then 'YES ' || reconstruction_year else reconstructed end
                                                                as "Reconstructed",
  lower(replace(building_condition, '_', ' '))                  as "Condition",
  energy_class                                                  as "Energy class\""""


@dataclass(frozen=True)
class Tag:
    """A template tag of a native query.

    type "text" / "number": a plain variable, used inside an optional [[ ... ]] clause.
    type "dimension": a field filter on `field` = (table or view, column); the SQL must select
    from that table without an alias and put {{name}} where a boolean condition goes.
    """

    name: str
    label: str
    type: str
    default: object = None
    field: tuple[str, str] | None = None
    widget: str = "string/="


@dataclass(frozen=True)
class Card:
    name: str
    sql: str
    display: str = "table"
    description: str = ""
    tags: tuple[Tag, ...] = ()
    viz: dict = field(default_factory=dict, hash=False, compare=False)
    # A view that may not exist yet (built by another package). If it is missing at provision
    # time the card is skipped with status pending-view instead of failing.
    requires: str | None = None


@dataclass(frozen=True)
class Text:
    """A markdown text card. "<<Dashboard name>>" becomes a link target to that dashboard."""

    text: str


@dataclass(frozen=True)
class Filter:
    """A dashboard filter. It drives the template tag `tag` on every card of the dashboard that
    has one (a field filter or a variable, whichever the card declares)."""

    id: str
    name: str
    tag: str
    type: str = "string/="
    default: object = None
    values: tuple = ()
    multi: bool = False


@dataclass(frozen=True)
class Place:
    item: Card | Text
    col: int
    row: int
    width: int
    height: int


@dataclass
class Dashboard:
    name: str
    description: str
    layout: list[Place]
    filters: list[Filter] = field(default_factory=list)

    def cards(self) -> list[Card]:
        return [p.item for p in self.layout if isinstance(p.item, Card)]


@dataclass(frozen=True)
class Stack:
    """Items stacked vertically in one column of a row: (item, height) pairs."""

    width: int
    items: tuple[tuple[Card | Text, int], ...]


def rows(*grid_rows: list) -> list[Place]:
    """Lays out rows left to right. A row holds (item, width, height) tuples or Stacks; each row
    starts below the tallest entry of the previous one."""
    places: list[Place] = []
    top = 0
    for row in grid_rows:
        col = 0
        row_height = 0
        for entry in row:
            if isinstance(entry, Stack):
                width, y = entry.width, top
                for item, height in entry.items:
                    places.append(Place(item, col, y, width, height))
                    y += height
                height = y - top
            else:
                item, width, height = entry
                places.append(Place(item, col, top, width, height))
            col += width
            row_height = max(row_height, height)
            if col > GRID_WIDTH:
                raise ValueError(f"row {row} overflows the {GRID_WIDTH}-column grid")
        top += row_height
    return places


def column_key(name: str) -> str:
    return json.dumps(["name", name], separators=(",", ":"))


def table_viz(*, links: tuple[str, ...] = ("url",), columns: dict | None = None) -> dict:
    """Table settings: the `links` columns render as clickable links to their own value."""
    settings: dict[str, dict] = {}
    for col in links:
        settings[column_key(col)] = {
            "view_as": "link",
            "link_text": "open ↗",
            "link_url": "{{" + col + "}}",
        }
    for col, opts in (columns or {}).items():
        settings.setdefault(column_key(col), {}).update(opts)
    return {"table.pivot": False, "column_settings": settings}


def property_link(col: str = "property_id", title: str = "Property") -> dict:
    """Column settings (for table_viz `columns`): the property id links to the web UI's property
    page (every listing, the merged price history, the map)."""
    return {
        col: {
            "view_as": "link",
            "link_text": "#{{" + col + "}} ↗",
            "link_url": WEB_BASE_URL + "/property/{{" + col + "}}",
            "column_title": title,
            "number_separators": ".",
        }
    }


def percent(col: str) -> dict:
    """Formats a 0..1 fraction column as a percentage."""
    return {column_key(col): {"number_style": "percent", "decimals": 1}}


def bar_viz(dimensions: list[str], metrics: list[str], *, stacked: bool = False,
            x_title: str | None = None, y_title: str | None = None) -> dict:
    viz: dict = {"graph.dimensions": dimensions, "graph.metrics": metrics,
                 "graph.show_values": False}
    if stacked:
        viz["stackable.stack_type"] = "stacked"
    if x_title:
        viz["graph.x_axis.title_text"] = x_title
    if y_title:
        viz["graph.y_axis.title_text"] = y_title
    return viz


def search_clause(column: str, tag: str) -> str:
    """Optional case- and diacritics-insensitive substring match of `column` against {{tag}}."""
    return (
        f"[[and {column} like '%' || lower(translate({{{{{tag}}}}}, '{ACCENTED}', '{PLAIN}')) || '%']]"
    )
