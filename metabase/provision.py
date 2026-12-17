"""Provision Metabase for the property tracker: admin account, data connection, collection,
cards and dashboards. Idempotent: items are found by name and updated in place.

Run with:  docker compose --profile tools run --rm metabase-provision
On the host (reads ../.env, talks to http://127.0.0.1:$METABASE_HOST_PORT):
           python -I metabase/provision.py

Environment (docker-compose.yml sets it for the container): MB_URL, MB_ADMIN_EMAIL,
MB_ADMIN_PASSWORD, TRACKER_DB_HOST, TRACKER_DB_PORT, TRACKER_DB_NAME, TRACKER_RO_USER,
TRACKER_RO_PASSWORD, and WEB_BASE_URL (P2-MB: the web UI's address for the property links;
default http://127.0.0.1:$APP_HOST_PORT). The data connection always uses TRACKER_DB_HOST as seen
from the Metabase container (default: db). Standard library only (the container is
python:3.12-slim).

Steps: wait for /api/health; run /api/setup on a fresh instance (otherwise log in); delete
Metabase's built-in Sample Database (it syncs hourly; the owner's rule is nothing more often than
once a day); ensure the "Tracker" connection (tracker_ro) with a once-a-day metadata sync and
field-value scan (SYNC_SCHEDULES: 08:00 Europe/Prague, after the 04:30 crawl and the 07:30 backup)
and sync it now; ensure the "Property Tracker" collection; create or update every card and
dashboard of metabase/dashboards. A card whose `requires` view does not exist yet is skipped with
status pending-view (a later run creates it). Exit code 0 unless something failed.

Only what differs from the spec is written (cards, dashboards, the connection's settings, the home
page), so a run right after another one reports "0 changes".
"""

from __future__ import annotations

import json
import re
import sys
import time
import uuid
from pathlib import Path

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))

import dashboards  # noqa: E402
import mbapi  # noqa: E402
import spec  # noqa: E402
from mbapi import MARKER, ApiError, Metabase, log, warn  # noqa: E402
from spec import Card, Dashboard, Text  # noqa: E402

# Fixed namespace, so a template tag keeps its id from run to run.
TAG_NAMESPACE = uuid.UUID("7f6c2f8e-5d0a-4a43-9c55-2b8e0b7a51d4")
# PostGIS and Flyway tables: hidden from Metabase's data browser (native SQL still works).
HIDDEN_TABLES = ("spatial_ref_sys", "geography_columns", "geometry_columns", "flyway_schema_history")
TAG_PATTERN = re.compile(r"\{\{\s*([A-Za-z0-9_]+)\s*\}\}")
# The user's rule: every job once a day. Metabase's own defaults sync the schema hourly; the
# tracker's data changes once a day (crawl 04:30), so both Metabase jobs run daily at 08:00
# (Metabase's JVM time zone, JAVA_TIMEZONE=Europe/Prague in compose). Needs
# "let-user-control-scheduling" in the connection details.
SYNC_SCHEDULES = {
    "metadata_sync": {"schedule_type": "daily", "schedule_hour": 8, "schedule_minute": 0,
                      "schedule_day": None, "schedule_frame": None},
    "cache_field_values": {"schedule_type": "daily", "schedule_hour": 8, "schedule_minute": 0,
                           "schedule_day": None, "schedule_frame": None},
}
LINK_PATTERN = re.compile(r"<<([^<>]+)>>")


# --------------------------------------------------------------------------------------------
# Helpers: the WEB_BASE_URL token, comparing what Metabase stores with the spec
# --------------------------------------------------------------------------------------------
def resolve(value, web_base: str):
    """Fills the WEB_BASE_URL token (spec.WEB_BASE_URL) into every string of a settings value."""
    if isinstance(value, str):
        return value.replace(spec.WEB_BASE_URL, web_base)
    if isinstance(value, dict):
        return {k: resolve(v, web_base) for k, v in value.items()}
    if isinstance(value, list):
        return [resolve(v, web_base) for v in value]
    return value


def canonical(value) -> str:
    """A stable text form for comparing API values (key order and None vs missing ignored)."""
    def strip(v):
        if isinstance(v, dict):
            return {k: strip(x) for k, x in v.items() if x is not None}
        if isinstance(v, list):
            return [strip(x) for x in v]
        return v
    return json.dumps(strip(value), sort_keys=True, ensure_ascii=False, default=str)


def differing(current: dict, wanted: dict) -> list[str]:
    """Names of the keys of `wanted` whose canonical form differs in `current`."""
    return [k for k in wanted if canonical(current.get(k)) != canonical(wanted[k])]


# --------------------------------------------------------------------------------------------
# Spec checks (before any API call)
# --------------------------------------------------------------------------------------------
def validate_spec() -> None:
    names = {d.name for d in dashboards.ALL}
    for card in dashboards.all_cards():
        used = set(TAG_PATTERN.findall(card.sql))
        declared = {t.name for t in card.tags}
        if used != declared:
            raise ValueError(
                f"card {card.name!r}: SQL uses tags {sorted(used)}, declares {sorted(declared)}"
            )
    for dashboard in dashboards.ALL:
        tags = {t.name for c in dashboard.cards() for t in c.tags}
        for f in dashboard.filters:
            if f.tag not in tags:
                raise ValueError(f"dashboard {dashboard.name!r}: filter {f.id!r} drives no card")
        for place in dashboard.layout:
            if isinstance(place.item, Text):
                for target in LINK_PATTERN.findall(place.item.text):
                    if target not in names:
                        raise ValueError(
                            f"dashboard {dashboard.name!r}: link to unknown dashboard {target!r}"
                        )


# --------------------------------------------------------------------------------------------
# Instance, connection, collection
# --------------------------------------------------------------------------------------------
def setup_or_login(mb: Metabase, s: dict[str, str]) -> None:
    props = mb.get("/api/session/properties")
    if not props.get("has-user-setup"):
        token = props.get("setup-token")
        if not token:
            raise RuntimeError("Metabase is not set up and offers no setup token")
        mb.post(
            "/api/setup",
            {
                "token": token,
                "user": {
                    "email": s["MB_ADMIN_EMAIL"],
                    "password": s["MB_ADMIN_PASSWORD"],
                    "first_name": "Tracker",
                    "last_name": "Admin",
                },
                "prefs": {"site_name": mbapi.SITE_NAME, "site_locale": "en"},
            },
        )
        log(f"setup: created admin {s['MB_ADMIN_EMAIL']}, site {mbapi.SITE_NAME!r}, locale en")
    else:
        log("setup: Metabase is already set up; logging in")
    mb.login(s["MB_ADMIN_EMAIL"], s["MB_ADMIN_PASSWORD"])

    # Tracking is off through MB_ANON_TRACKING_ENABLED=false in compose; make sure of it.
    props = mb.get("/api/session/properties")
    if props.get("anon-tracking-enabled"):
        try:
            mb.put("/api/setting/anon-tracking-enabled", {"value": False})
            log("setup: anonymous tracking switched off")
        except ApiError as e:
            warn(f"could not switch off anonymous tracking: {e}")
    else:
        log("setup: anonymous tracking is off")


def remove_sample_database(mb: Metabase) -> int:
    """Deletes Metabase's built-in Sample Database (is_sample): its metadata sync runs hourly, and
    the tracker does not use it. Metabase creates it only on a fresh install, so it stays gone.
    Its example cards go with it; the example collection ("Examples", is_sample), whose dashboard
    is then empty, moves to Metabase's trash. Returns the number of changes (0 when already done).
    """
    changes = 0
    remaining = 0
    for db in mbapi.items(mb.get("/api/database")):
        if not db.get("is_sample"):
            continue
        try:
            mb.request("DELETE", f"/api/database/{db['id']}")
            log(f"sample database: deleted {db.get('name')!r} (id {db['id']}) and its hourly sync")
            changes += 1
        except ApiError as e:
            remaining += 1
            warn(f"could not delete the sample database {db.get('name')!r} (id {db['id']}): {e};"
                 " delete it in Admin > Databases")
    if not changes and not remaining:
        log("sample database: none")
    if remaining:
        return changes
    for coll in mbapi.items(mb.get("/api/collection")):
        if coll.get("is_sample") and not coll.get("archived") and isinstance(coll.get("id"), int):
            try:
                mb.put(f"/api/collection/{coll['id']}", {"archived": True})
                log(f"sample content: collection {coll.get('name')!r} (id {coll['id']}) moved to"
                    " the trash")
                changes += 1
            except ApiError as e:
                warn(f"could not archive the sample collection {coll.get('name')!r}: {e}")
    return changes


def ensure_database(mb: Metabase, s: dict[str, str]) -> tuple[int, bool]:
    """Creates or updates the "Tracker" connection. Returns (id, changed)."""
    details = {
        "host": s["TRACKER_DB_HOST"],
        "port": int(s["TRACKER_DB_PORT"]),
        "dbname": s["TRACKER_DB_NAME"],
        "user": s["TRACKER_RO_USER"],
        "password": s["TRACKER_RO_PASSWORD"],
        "ssl": False,
        "tunnel-enabled": False,
        "schema-filters-type": "inclusion",
        "schema-filters-patterns": "public",
        "let-user-control-scheduling": True,
    }
    target = f"{details['user']}@{details['host']}:{details['port']}/{details['dbname']}"
    db = mbapi.find_database(mb)
    changed = True
    if db is None:
        db = mb.post(
            "/api/database",
            {"engine": "postgres", "name": mbapi.DATABASE_NAME, "details": details,
             "is_full_sync": True, "auto_run_queries": True, "schedules": SYNC_SCHEDULES},
        )
        log(f"database: created {mbapi.DATABASE_NAME!r} (id {db['id']}) -> {target}")
    else:
        current = mb.get(f"/api/database/{db['id']}")
        public = {k: v for k, v in details.items() if k != "password"}
        diff = differing(current.get("details") or {}, public)
        diff += [f"schedules.{job}" for job, want in SYNC_SCHEDULES.items()
                 if differing((current.get("schedules") or {}).get(job) or {}, want)]
        if not current.get("is_full_sync"):
            diff.append("is_full_sync")
        # The stored password is not readable: a working connection counts as unchanged.
        if not diff and not connection_works(mb, db["id"]):
            diff.append("password (the connection failed)")
        if diff:
            mb.put(f"/api/database/{db['id']}",
                   {"engine": "postgres", "details": details, "is_full_sync": True,
                    "schedules": SYNC_SCHEDULES})
            log(f"database: updated {mbapi.DATABASE_NAME!r} (id {db['id']}) -> {target};"
                f" changed: {', '.join(diff)}")
        else:
            changed = False
            log(f"database: {mbapi.DATABASE_NAME!r} (id {db['id']}) -> {target} unchanged")
    schedules = mb.get(f"/api/database/{db['id']}").get("schedules") or {}
    for job in ("metadata_sync", "cache_field_values"):
        got = schedules.get(job) or {}
        state = (f"{got.get('schedule_type')} at {got.get('schedule_hour')}:"
                 f"{got.get('schedule_minute') or 0:02d}")
        if got.get("schedule_type") != "daily" or got.get("schedule_hour") != 8:
            warn(f"database: {job} is {state}, expected daily at 8:00")
        else:
            log(f"database: {job} {state}")
    return db["id"], changed


def connection_works(mb: Metabase, db_id: int) -> bool:
    try:
        return mbapi.native_query(mb, db_id, "select 1").get("status") == "completed"
    except ApiError:
        return False


def sync_and_wait(mb: Metabase, db_id: int, needed: set[tuple[str, str]],
                  timeout: float = 600) -> dict[tuple[str, str], int]:
    """Triggers a schema sync and waits until it is done and every needed (table, column) is
    known. Returns the field ids of all columns in schema public."""
    mb.post(f"/api/database/{db_id}/sync_schema")
    log("sync: started, waiting")
    deadline = time.monotonic() + timeout
    time.sleep(2)
    while True:
        db = mb.get(f"/api/database/{db_id}")
        meta = mb.get(f"/api/database/{db_id}/metadata?include_hidden=true")
        fields = {
            (t["name"], f["name"]): f["id"]
            for t in meta.get("tables", [])
            if t.get("schema") == "public"
            for f in t.get("fields", [])
        }
        missing = sorted(needed - fields.keys())
        if db.get("initial_sync_status") == "complete" and not missing:
            tables = [t for t in meta.get("tables", []) if t.get("schema") == "public"]
            log(f"sync: done, {len(tables)} tables and views in schema public")
            for t in tables:
                if t["name"] in HIDDEN_TABLES and t.get("visibility_type") != "hidden":
                    mb.put(f"/api/table/{t['id']}", {"visibility_type": "hidden"})
            return fields
        if time.monotonic() > deadline:
            raise RuntimeError(
                f"sync did not finish in {timeout:.0f} s (status {db.get('initial_sync_status')},"
                f" missing {missing[:5]})"
            )
        time.sleep(3)


def ensure_collection(mb: Metabase) -> tuple[int, bool]:
    coll = mbapi.find_collection(mb)
    if coll is None:
        coll = mb.post(
            "/api/collection",
            {"name": mbapi.COLLECTION_NAME,
             "description": "Dashboards of the property tracker. " + MARKER},
        )
        log(f"collection: created {mbapi.COLLECTION_NAME!r} (id {coll['id']})")
        return coll["id"], True
    log(f"collection: {mbapi.COLLECTION_NAME!r} exists (id {coll['id']})")
    return coll["id"], False


# --------------------------------------------------------------------------------------------
# Cards
# --------------------------------------------------------------------------------------------
def describe(text: str) -> str:
    return f"{text}\n\n{MARKER}" if text else MARKER


def template_tags(card: Card, field_ids: dict[tuple[str, str], int]) -> dict:
    tags = {}
    for t in card.tags:
        tag = {
            "id": str(uuid.uuid5(TAG_NAMESPACE, f"{card.name}/{t.name}")),
            "name": t.name,
            "display-name": t.label,
            "type": t.type,
            "required": False,
        }
        if t.type == "dimension":
            tag["dimension"] = ["field", field_ids[t.field], None]
            tag["widget-type"] = t.widget
        if t.default is not None:
            tag["default"] = t.default
        tags[t.name] = tag
    return tags


def tag_key(tag: dict) -> str:
    """A template tag reduced to what the spec sets; the field id of a dimension wherever it sits
    (["field", 12, null] as sent, ["field", {options}, 12] as Metabase 0.65 returns it)."""
    dim = tag.get("dimension")
    field_id = None
    if isinstance(dim, list):
        field_id = next((x for x in dim[1:] if isinstance(x, int)), None)
    return canonical([tag.get("id"), tag.get("name"), tag.get("display-name"), tag.get("type"),
                      bool(tag.get("required")), tag.get("widget-type"), tag.get("default"),
                      field_id])


def card_state(card: dict) -> dict:
    """The parts of a card the spec sets, from either query format (legacy "native" or the
    MBQL 5 "stages" Metabase 0.65 returns)."""
    query = card.get("dataset_query") or {}
    if "stages" in query:
        stage = (query.get("stages") or [{}])[0]
        sql, tags = stage.get("native"), stage.get("template-tags") or []
    else:
        native = query.get("native") or {}
        sql, tags = native.get("query"), native.get("template-tags") or {}
    if isinstance(tags, dict):
        tags = list(tags.values())
    return {
        "name": card.get("name"),
        "description": card.get("description"),
        "display": card.get("display"),
        "type": card.get("type"),
        "collection_id": card.get("collection_id"),
        "archived": bool(card.get("archived")),
        "visualization_settings": card.get("visualization_settings") or {},
        "database": query.get("database"),
        "sql": sql,
        "tags": sorted(tag_key(t) for t in tags),
    }


def archive_stale(mb: Metabase, model: str, existing: dict[str, list[dict]], wanted: set[str]):
    """Archives items of this tool (description carries MARKER) whose name left the spec."""
    archived = 0
    for name, found in existing.items():
        if name in wanted:
            continue
        for item in found:
            full = mb.get(f"/api/{model}/{item['id']}")
            if MARKER in (full.get("description") or ""):
                mb.put(f"/api/{model}/{item['id']}", {"archived": True})
                log(f"{model}: archived stale {name!r} (id {item['id']})")
                archived += 1
    return archived


def upsert_cards(mb: Metabase, db_id: int, coll_id: int, field_ids, missing_views: set[str],
                 web_base: str):
    existing: dict[str, list[dict]] = {}
    for item in mbapi.collection_items(mb, coll_id, "card"):
        existing.setdefault(item["name"], []).append(item)

    card_ids: dict[str, int] = {}
    stats: dict[str, list[str]] = {"created": [], "updated": [], "unchanged": [],
                                   "pending-view": [], "archived": []}
    for card in dashboards.all_cards():
        if card.requires in missing_views:
            stats["pending-view"].append(card.name)
            warn(f"pending-view: {card.name!r} skipped, view {card.requires} does not exist yet")
            continue
        body = {
            "name": card.name,
            "description": describe(card.description),
            "display": card.display,
            "type": "question",
            "collection_id": coll_id,
            "visualization_settings": resolve(card.viz, web_base),
            "dataset_query": {
                "database": db_id,
                "type": "native",
                "native": {"query": card.sql.strip(),
                           "template-tags": template_tags(card, field_ids)},
            },
        }
        matches = sorted(existing.get(card.name, []), key=lambda i: i["id"])
        if matches:
            card_id = matches[0]["id"]
            diff = differing(card_state(mb.get(f"/api/card/{card_id}")), card_state(body))
            if diff:
                mb.put(f"/api/card/{card_id}", body)
                stats["updated"].append(card.name)
                log(f"card: updated {card.name!r} ({', '.join(diff)})")
            else:
                stats["unchanged"].append(card.name)
            for dup in matches[1:]:
                warn(f"duplicate card {card.name!r} (id {dup['id']}) archived")
                mb.put(f"/api/card/{dup['id']}", {"archived": True})
                stats["archived"].append(card.name)
        else:
            card_id = mb.post("/api/card", body)["id"]
            stats["created"].append(card.name)
            log(f"card: created {card.name!r} (id {card_id})")
        card_ids[card.name] = card_id

    archived = archive_stale(mb, "card", existing, {c.name for c in dashboards.all_cards()})
    stats["archived"] += ["stale"] * archived
    return card_ids, stats


# --------------------------------------------------------------------------------------------
# Dashboards
# --------------------------------------------------------------------------------------------
def ensure_dashboards(mb: Metabase, coll_id: int) -> tuple[dict[str, int], dict[str, list]]:
    """Finds or creates every dashboard (empty), so text cards can link to all of them."""
    existing: dict[str, list[dict]] = {}
    for item in mbapi.collection_items(mb, coll_id, "dashboard"):
        existing.setdefault(item["name"], []).append(item)
    ids: dict[str, int] = {}
    stats: dict[str, list[str]] = {"created": [], "archived": []}
    for position, dashboard in enumerate(dashboards.ALL, start=1):
        matches = sorted(existing.get(dashboard.name, []), key=lambda i: i["id"])
        if matches:
            ids[dashboard.name] = matches[0]["id"]
            for dup in matches[1:]:
                warn(f"duplicate dashboard {dashboard.name!r} (id {dup['id']}) archived")
                mb.put(f"/api/dashboard/{dup['id']}", {"archived": True})
                stats["archived"].append(dashboard.name)
        else:
            created = mb.post(
                "/api/dashboard",
                {"name": dashboard.name, "description": describe(dashboard.description),
                 "collection_id": coll_id, "collection_position": position},
            )
            ids[dashboard.name] = created["id"]
            stats["created"].append(dashboard.name)
            log(f"dashboard: created {dashboard.name!r} (id {created['id']})")
    archived = archive_stale(mb, "dashboard", existing, {d.name for d in dashboards.ALL})
    stats["archived"] += ["stale"] * archived
    return ids, stats


def parameter(f) -> dict:
    param = {
        "id": f.id,
        "name": f.name,
        "slug": f.id,
        "type": f.type,
        "sectionId": "number" if f.type.startswith("number") else "string",
        "isMultiSelect": f.multi,
        "default": f.default,
    }
    if f.values:
        param["values_query_type"] = "list"
        param["values_source_type"] = "static-list"
        param["values_source_config"] = {"values": list(f.values)}
    else:
        param["values_query_type"] = "none"
    return param


def text_settings(text: str, dash_ids: dict[str, int], web_base: str) -> dict:
    text = LINK_PATTERN.sub(lambda m: f"/dashboard/{dash_ids[m.group(1)]}", text)
    return {
        "virtual_card": {"name": None, "display": "text", "visualization_settings": {},
                         "dataset_query": {}, "archived": False},
        "text": resolve(text.strip(), web_base),
        "text.align_vertical": "top",
    }


def pending_text(card: Card) -> Text:
    return Text(
        f"**Pending:** *{card.name}* needs the view `{card.requires}`, which does not exist yet."
        " Re-run `docker compose --profile tools run --rm metabase-provision` once it does."
    )


def dashcard_key(dc: dict) -> str:
    """A dashcard reduced to what the spec sets: place, card, filter mappings, text."""
    viz = dc.get("visualization_settings") or {}
    return canonical([
        dc.get("card_id"), dc.get("row"), dc.get("col"), dc.get("size_x"), dc.get("size_y"),
        sorted(canonical([m.get("parameter_id"), m.get("card_id"), (m.get("target") or [])[:2]])
               for m in dc.get("parameter_mappings") or []),
        None if dc.get("card_id") else [viz.get("text"), viz.get("text.align_vertical")],
        viz if dc.get("card_id") else None,
    ])


def dashboard_state(d: dict) -> dict:
    keys = ("id", "name", "slug", "type", "sectionId", "isMultiSelect", "default",
            "values_query_type", "values_source_type", "values_source_config")
    return {
        "name": d.get("name"),
        "description": d.get("description"),
        "collection_id": d.get("collection_id"),
        "collection_position": d.get("collection_position"),
        "width": d.get("width"),
        "auto_apply_filters": d.get("auto_apply_filters"),
        "archived": bool(d.get("archived")),
        "parameters": [canonical({k: p.get(k) for k in keys}) for p in d.get("parameters") or []],
        "dashcards": sorted(dashcard_key(dc) for dc in d.get("dashcards") or []),
    }


def update_dashboard(mb: Metabase, dashboard: Dashboard, position: int, dash_id: int,
                     coll_id: int, card_ids: dict[str, int], dash_ids: dict[str, int],
                     web_base: str) -> list[str]:
    """Replaces the dashboard's filters and cards with the spec, reusing dashcard ids: a question
    keeps its dashcard, text cards are matched in reading order. Writes only when something
    differs; returns the names of the parts that did."""
    current = mb.get(f"/api/dashboard/{dash_id}")
    old = current.get("dashcards") or []
    old_by_card = {dc["card_id"]: dc["id"] for dc in old if dc.get("card_id")}
    old_text_ids = [
        dc["id"]
        for dc in sorted((dc for dc in old if not dc.get("card_id")),
                         key=lambda dc: (dc.get("row", 0), dc.get("col", 0), dc["id"]))
    ]

    next_new = -1
    dashcards = []
    for place in dashboard.layout:
        item = place.item
        if isinstance(item, Card) and item.name not in card_ids:
            item = pending_text(item)
        entry = {"row": place.row, "col": place.col, "size_x": place.width,
                 "size_y": place.height, "series": []}
        if isinstance(item, Card):
            card_id = card_ids[item.name]
            entry["card_id"] = card_id
            entry["visualization_settings"] = {}
            entry["parameter_mappings"] = [
                {
                    "parameter_id": f.id,
                    "card_id": card_id,
                    "target": ["dimension" if tag.type == "dimension" else "variable",
                               ["template-tag", tag.name]],
                }
                for f in dashboard.filters
                for tag in item.tags
                if tag.name == f.tag
            ]
            reuse = old_by_card.pop(card_id, None)
        else:
            entry["card_id"] = None
            entry["visualization_settings"] = text_settings(item.text, dash_ids, web_base)
            entry["parameter_mappings"] = []
            reuse = old_text_ids.pop(0) if old_text_ids else None
        if reuse is None:
            reuse, next_new = next_new, next_new - 1
        entry["id"] = reuse
        dashcards.append(entry)

    body = {
        "name": dashboard.name,
        "description": describe(dashboard.description),
        "collection_id": coll_id,
        "collection_position": position,
        "width": "full",
        "auto_apply_filters": True,
        "archived": False,
        "parameters": [parameter(f) for f in dashboard.filters],
        "dashcards": dashcards,
    }
    diff = differing(dashboard_state(current), dashboard_state(body))
    if diff:
        body.pop("archived")
        mb.put(f"/api/dashboard/{dash_id}", body)
    return diff


def set_homepage(mb: Metabase, dash_id: int) -> bool:
    try:
        if (mb.get("/api/setting/custom-homepage") is True
                and mb.get("/api/setting/custom-homepage-dashboard") == dash_id):
            log(f"homepage: {dashboards.HOME!r} (unchanged)")
            return False
        mb.put("/api/setting/custom-homepage", {"value": True})
        mb.put("/api/setting/custom-homepage-dashboard", {"value": dash_id})
        log(f"homepage: {dashboards.HOME!r}")
        return True
    except ApiError as e:
        warn(f"could not set the homepage dashboard: {e}")
        return False


# --------------------------------------------------------------------------------------------
def main() -> int:
    validate_spec()
    s = mbapi.load_settings()
    mbapi.require(s, "MB_ADMIN_PASSWORD", "TRACKER_RO_PASSWORD")
    web_base = s["WEB_BASE_URL"]
    mb = Metabase(s["MB_URL"])
    log(f"metabase: waiting for {s['MB_URL']}/api/health")
    mb.wait_healthy()

    setup_or_login(mb, s)
    changes = remove_sample_database(mb)
    db_id, db_changed = ensure_database(mb, s)
    changes += db_changed
    needed = {t.field for c in dashboards.all_cards() for t in c.tags if t.field}
    field_ids = sync_and_wait(mb, db_id, needed)

    optional_views = sorted({c.requires for c in dashboards.all_cards() if c.requires})
    missing_views = {v for v in optional_views if not mbapi.relation_exists(mb, db_id, v)}
    for view in optional_views:
        state = "MISSING, its cards are pending" if view in missing_views else "present"
        log(f"view {view}: {state}")

    log(f"web UI links: {web_base}/property/<id> (WEB_BASE_URL)")
    coll_id, coll_created = ensure_collection(mb)
    changes += coll_created
    card_ids, card_stats = upsert_cards(mb, db_id, coll_id, field_ids, missing_views, web_base)
    dash_ids, dash_stats = ensure_dashboards(mb, coll_id)
    dash_updated, dash_unchanged = [], []
    for position, dashboard in enumerate(dashboards.ALL, start=1):
        diff = update_dashboard(mb, dashboard, position, dash_ids[dashboard.name], coll_id,
                                card_ids, dash_ids, web_base)
        if diff and dashboard.name not in dash_stats["created"]:
            dash_updated.append(dashboard.name)
            log(f"dashboard: updated {dashboard.name!r} ({', '.join(diff)})")
        elif not diff:
            dash_unchanged.append(dashboard.name)
    changes += set_homepage(mb, dash_ids[dashboards.HOME])
    changes += sum(len(card_stats[k]) for k in ("created", "updated", "archived"))
    changes += len(dash_stats["created"]) + len(dash_updated) + len(dash_stats["archived"])

    cards_now = len(mbapi.collection_items(mb, coll_id, "card"))
    dashboards_now = len(mbapi.collection_items(mb, coll_id, "dashboard"))
    log("")
    log(f"cards:      created {len(card_stats['created'])}, updated {len(card_stats['updated'])},"
        f" unchanged {len(card_stats['unchanged'])}, archived {len(card_stats['archived'])},"
        f" pending-view {len(card_stats['pending-view'])}; {cards_now} in the collection")
    log(f"dashboards: created {len(dash_stats['created'])}, updated {len(dash_updated)},"
        f" unchanged {len(dash_unchanged)}, archived {len(dash_stats['archived'])};"
        f" {dashboards_now} in the collection")
    for name in card_stats["pending-view"]:
        log(f"  pending-view: {name}")
    log(f"changes: {changes}" + (" (everything was up to date)" if changes == 0 else ""))
    log(f"start with dashboard {dash_ids[dashboards.HOME]} ({dashboards.HOME!r}) on the host's"
        " METABASE_HOST_PORT, e.g. http://127.0.0.1:23000")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ApiError, RuntimeError, ValueError, KeyError, OSError) as e:
        print(f"ERROR: {mbapi.redact(str(e))}", file=sys.stderr)
        sys.exit(1)
