"""Shared helpers for provision.py and verify.py: settings, a small Metabase API client, lookups.

Standard library only (the provisioning container is python:3.12-slim).
"""

from __future__ import annotations

import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent

COLLECTION_NAME = "Property Tracker"
DATABASE_NAME = "Tracker"
SITE_NAME = "Property Tracker"
# Appended to the description of every card and dashboard this tool manages. provision.py only
# archives stale items that carry it, so cards a person adds to the collection are left alone.
MARKER = "Managed by metabase/provision.py; edits are overwritten on the next run."

_SECRETS: list[str] = []

# Card names contain "m²"; a Windows console code page cannot print every character.
for _stream in (sys.stdout, sys.stderr):
    try:
        _stream.reconfigure(errors="replace")
    except (AttributeError, ValueError):
        pass


def log(message: str) -> None:
    print(message, flush=True)


def warn(message: str) -> None:
    print(f"WARNING: {message}", flush=True)


def redact(text: str) -> str:
    for secret in _SECRETS:
        text = text.replace(secret, "***")
    return text


def _parse_dotenv(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key, value = key.strip(), value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "'\"":
            value = value[1:-1]
        elif " #" in value:
            value = value.split(" #", 1)[0].rstrip()
        values[key] = value
    return values


def load_settings() -> dict[str, str]:
    """Settings from the environment (compose sets them for the container). On the host, keys the
    environment lacks come from the repository's .env, and the URL defaults to the published port.
    """
    env = dict(os.environ)
    dotenv = HERE.parent / ".env"
    file_values = _parse_dotenv(dotenv) if dotenv.is_file() else {}

    def get(key: str, default: str = "") -> str:
        value = env.get(key)
        if value is None or value == "":
            value = file_values.get(key, default)
        return value if value != "" else default

    port = get("METABASE_HOST_PORT", "23000")
    app_port = get("APP_HOST_PORT", "28080")
    settings = {
        "MB_URL": get("MB_URL", f"http://127.0.0.1:{port}"),
        # The web UI as the browser that opens Metabase reaches it (P2-MB): property cards link to
        # WEB_BASE_URL/property/<id>. Default: this PC; set the LAN address in .env for other
        # devices.
        "WEB_BASE_URL": get("WEB_BASE_URL", f"http://127.0.0.1:{app_port}").rstrip("/"),
        "MB_ADMIN_EMAIL": get("MB_ADMIN_EMAIL", "admin@example.com"),
        "MB_ADMIN_PASSWORD": get("MB_ADMIN_PASSWORD"),
        "TRACKER_DB_HOST": get("TRACKER_DB_HOST", "db"),
        "TRACKER_DB_PORT": get("TRACKER_DB_PORT", "5432"),
        "TRACKER_DB_NAME": get("TRACKER_DB_NAME", get("POSTGRES_DB", "tracker")),
        "TRACKER_RO_USER": get("TRACKER_RO_USER", "tracker_ro"),
        "TRACKER_RO_PASSWORD": get("TRACKER_RO_PASSWORD"),
    }
    for key in ("MB_ADMIN_PASSWORD", "TRACKER_RO_PASSWORD"):
        if settings[key]:
            _SECRETS.append(settings[key])
    return settings


def require(settings: dict[str, str], *keys: str) -> None:
    missing = [k for k in keys if not settings.get(k) or settings[k] == "change-me"]
    if missing:
        sys.exit(f"ERROR: set {', '.join(missing)} in .env (see .env.example)")
    web = settings.get("WEB_BASE_URL", "")
    if not web.startswith(("http://", "https://")) or any(c in web for c in " {}<>\"'"):
        sys.exit("ERROR: WEB_BASE_URL must be an http(s) URL such as http://localhost:28080")


class ApiError(Exception):
    def __init__(self, method: str, path: str, status: int, body: str):
        self.status = status
        self.body = body
        super().__init__(redact(f"{method} {path} -> HTTP {status}: {body[:1500]}"))


class Metabase:
    """Minimal JSON client. Talks to a local Metabase only, so system proxies are bypassed."""

    def __init__(self, url: str):
        self.url = url.rstrip("/")
        self.session: str | None = None
        self._opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(self, method: str, path: str, body=None, timeout: float = 180):
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(self.url + path, data=data, method=method)
        req.add_header("Accept", "application/json")
        if data is not None:
            req.add_header("Content-Type", "application/json")
        if self.session:
            req.add_header("X-Metabase-Session", self.session)
        try:
            with self._opener.open(req, timeout=timeout) as resp:
                raw = resp.read()
        except urllib.error.HTTPError as e:
            raise ApiError(method, path, e.code, e.read().decode("utf-8", "replace")) from None
        if not raw:
            return None
        try:
            return json.loads(raw)
        except ValueError:
            return raw.decode("utf-8", "replace")

    def get(self, path: str, **kw):
        return self.request("GET", path, **kw)

    def post(self, path: str, body=None, **kw):
        return self.request("POST", path, {} if body is None else body, **kw)

    def put(self, path: str, body, **kw):
        return self.request("PUT", path, body, **kw)

    def wait_healthy(self, timeout: float = 600) -> None:
        deadline = time.monotonic() + timeout
        last = ""
        while time.monotonic() < deadline:
            try:
                health = self.get("/api/health", timeout=10)
                if isinstance(health, dict) and health.get("status") == "ok":
                    return
                last = str(health)
            except (ApiError, OSError) as e:
                last = str(e)
            time.sleep(5)
        sys.exit(f"ERROR: Metabase at {self.url} is not healthy after {timeout:.0f} s ({last})")

    def login(self, email: str, password: str) -> None:
        try:
            session = self.post("/api/session", {"username": email, "password": password})
        except ApiError as e:
            if e.status in (400, 401):
                sys.exit(
                    f"ERROR: Metabase login as {email} failed (HTTP {e.status}). The admin account"
                    " already exists with another password: use that one in MB_ADMIN_PASSWORD,"
                    " or reset it in Metabase."
                )
            raise
        self.session = session["id"]


def items(payload) -> list:
    """API lists come either bare or wrapped as {"data": [...]}."""
    if isinstance(payload, dict) and "data" in payload:
        return payload["data"]
    return payload or []


def find_collection(mb: Metabase) -> dict | None:
    for c in items(mb.get("/api/collection")):
        if (
            c.get("name") == COLLECTION_NAME
            and not c.get("archived")
            and c.get("personal_owner_id") is None
            and isinstance(c.get("id"), int)
        ):
            return c
    return None


def collection_items(mb: Metabase, collection_id: int, model: str) -> list[dict]:
    path = f"/api/collection/{collection_id}/items?models={model}&show-dashboard-questions=true"
    return [i for i in items(mb.get(path)) if i.get("model") == model and not i.get("archived")]


def find_database(mb: Metabase) -> dict | None:
    for db in items(mb.get("/api/database")):
        if db.get("name") == DATABASE_NAME:
            return db
    return None


def native_query(mb: Metabase, database_id: int, sql: str) -> dict:
    """Runs ad-hoc SQL through Metabase (as tracker_ro). Returns the dataset response."""
    return mb.post(
        "/api/dataset",
        {"database": database_id, "type": "native", "native": {"query": sql}},
    )


def relation_exists(mb: Metabase, database_id: int, name: str) -> bool:
    """True if the tracker database has this table or view (checked live, not from Metabase's sync)."""
    result = native_query(
        mb, database_id, f"select to_regclass('public.{name}') is not null as present"
    )
    if result.get("status") != "completed":
        raise RuntimeError(f"probe for {name} failed: {result.get('error')}")
    return bool(result["data"]["rows"][0][0])
