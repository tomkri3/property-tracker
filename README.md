# property-tracker
Collect and analyse property prices and ocasions

## Tracker: run locally

The tracker (Spring Boot, Java 25) collects flat and house listings for sale in Moravskoslezský
kraj, keeps their price history and serves a watchlist API; Metabase shows the dashboards.
Design: [`docs/PLAN.md`](docs/PLAN.md). Contracts, configuration keys and ownership:
[`docs/CONTRACTS.md`](docs/CONTRACTS.md). Running it on an always-on server (bind addresses,
secrets, database roles, backups, schedules, privacy maintenance): [`docs/DEPLOY.md`](docs/DEPLOY.md).

**Prerequisites:** Docker with Compose v2. For building and testing outside Docker: JDK 25 (the
Gradle wrapper downloads Gradle itself) and Python 3 for the helper scripts.

1. **Configure.** Copy `.env.example` to `.env` and replace every `change-me` (generate each with
   `python -c "import secrets; print(secrets.token_urlsafe(32))"`). The ten secrets are
   `POSTGRES_PASSWORD`, `TRACKER_APP_PASSWORD`, `TRACKER_RO_PASSWORD`, `METABASE_DB_PASSWORD`,
   `TRACKER_BACKUP_PASSWORD`, `MB_ADMIN_PASSWORD`, `MB_ENCRYPTION_SECRET_KEY`, `TRACKER_API_TOKEN`,
   `TRACKER_HASH_SALT` and `WEB_PASSWORD`: each at least 16 characters, without `$`, none reused.
   Also choose the web UI's user name `WEB_USERNAME`. On a
   development machine set `CRAWL_SCHEDULE_ENABLED=false`, and in any checkout that is not the
   live stack also `COMPOSE_PROJECT_NAME` and other `*_HOST_PORT` values. Check the file (neither
   script prints a value):

   ```
   python -I tools/check_env_keys.py --env .env       # every key present
   python -I tools/check_env_secrets.py --env .env    # every secret real
   ```

2. **Start the stack** (db, scraper, metabase, backup):

   ```
   docker compose up -d --build
   docker compose ps
   ```

   | Service | URL (default ports, bound to `BIND_ADDRESS` / `DB_BIND_ADDRESS` = 127.0.0.1) |
   |---|---|
   | Web UI | `http://127.0.0.1:28080/` (log in with `WEB_USERNAME` / `WEB_PASSWORD`): properties with filters, property pages with price history and map, watchlist, removed / probably sold |
   | Tracker API | `http://127.0.0.1:28080/api/…`: `Authorization: Bearer $TRACKER_API_TOKEN`; a web login does not open the API. `/actuator/health` is open |
| MCP endpoint | `http://127.0.0.1:28080/mcp`: `Authorization: Bearer $TRACKER_MCP_TOKEN`, a token of its own, valid only there (the API token does not open `/mcp`, the MCP token does not open `/api/**`) |
   | Metabase | `http://127.0.0.1:23000` (admin: `MB_ADMIN_EMAIL` / `MB_ADMIN_PASSWORD` once provisioned) |
   | PostgreSQL + PostGIS | `127.0.0.1:25432`, database `tracker`. For SQL use the read-only role `tracker_ro` (`TRACKER_RO_PASSWORD`); the app runs as `tracker_app`, Metabase as `metabase_app`, the backup as `tracker_backup`; the superuser `POSTGRES_USER` is only for admin work (roles: `docs/DEPLOY.md` §5) |

   ```
   curl -s 127.0.0.1:28080/actuator/health
   curl -s -H "Authorization: Bearer $TRACKER_API_TOKEN" 127.0.0.1:28080/api/...
   docker compose --profile tools run --rm metabase-provision   # one-off Metabase setup
   ```

   **Web UI and plain HTTP.** The web UI is served over plain HTTP, also when `BIND_ADDRESS`
   makes it reachable on the LAN (e.g. `http://<LAN-IP>:28080/`). The login password, the
   session cookie and the API token then cross the network unencrypted: use it only on a network
   you trust (home LAN or VPN), never on a public one, and never expose the port to the internet.
   The session cookie is `HttpOnly` and `SameSite=Lax`, not `Secure` (it would not come back over
   HTTP); every form carries a CSRF token. After 10 failed logins within 15 minutes from one
   address, that address cannot log in for the rest of the 15 minutes (behind Docker Desktop all
   LAN clients may share one address, so the lockout can then hit everyone; a restart clears it).
   Map tiles come from OpenStreetMap, loaded by your browser.

   **Schedule: once a day** (Europe/Prague): 04:30 FULL crawl of idnes, bezrealitky, RE/MAX and
   bazos (each followed by its detail queue), 05:45 RE/MAX RECONCILE, 06:30 watchlist refresh,
   07:30 backup, 08:00 Metabase sync. About 700–800 requests a day to the four sites, paced at
   least 2 s apart per host. It runs only with `CRAWL_SCHEDULE_ENABLED=true`; to stop it set
   `false` and run `docker compose up -d --no-deps scraper`. Details: `docs/DEPLOY.md` §8.

3. **Backups.** The `backup` service writes `pg_dump -Fc` files of the tracker and metabase
   databases to `./backups` every day at `BACKUP_TIME` (and at start when a dump is due, retrying
   hourly after a failure) and keeps `BACKUP_KEEP_DAYS` days; it is unhealthy in `docker compose ps`
   when a dump is older than 26 h. Take one now with
   `docker compose exec backup /bin/bash /backup/backup.sh --once`; restore with `pg_restore`
   (`docs/DEPLOY.md` §6).

4. **Stop** with `docker compose down`. Data stays in the volume `property-tracker_pgdata`; only
   `docker compose down -v` deletes it.

**Build and test without Docker** (Testcontainers needs a running Docker):

```
./gradlew build                 # compile, unit + Testcontainers tests, spotlessCheck
./gradlew spotlessApply         # format (google-java-format)
./gradlew bootRun               # app on :28080 against the compose db on 127.0.0.1:25432
./gradlew liveTest -Plive.source=idnes -Plive.maxPages=1   # live smoke test: real requests
```

`bootRun` reads the same environment variables as the container but does not load `.env`; export
at least `TRACKER_APP_PASSWORD` (the app connects as `tracker_app`), `TRACKER_API_TOKEN`,
`TRACKER_HASH_SALT`, `WEB_USERNAME` and `WEB_PASSWORD` first. The app refuses to start while a
secret is blank, `change-me` or shorter than 16 characters (or `WEB_USERNAME` is blank or
`change-me`). All secrets and the server checklist: `tools/check_env_secrets.py`
and [`docs/DEPLOY.md`](docs/DEPLOY.md).

## Properties: one flat or house across sites

Listings of the same flat or house (several sites, re-posts) are grouped into a **property**
(`listing.property_id`, views `v_property` and `v_interest_properties`; rules and evidence in
[`docs/CONTRACTS.md`](docs/CONTRACTS.md) §5.6). The matching runs by itself after every crawl, watchlist
add and re-fetch; it sends no requests. After a fresh install or a change of the
`tracker.property.*` settings, rebuild it once:

```
curl -s -X POST -H "Authorization: Bearer $TRACKER_API_TOKEN" "127.0.0.1:28080/api/admin/match-properties?full=true"
```

A removed listing that a later listing of the same property followed within 60 days is
`relisted` (a re-post, not a sale). The web UI lists properties; Metabase still shows listings.

## MCP server: the watchlist from a Claude session

The app serves an [MCP](https://modelcontextprotocol.io) server at **`/mcp`** (streamable HTTP,
stateless: one JSON-RPC request per POST, answered with JSON; protocol versions 2025-03-26,
2025-06-18 and 2025-11-25; built on the official MCP Java SDK). It needs
`Authorization: Bearer $TRACKER_MCP_TOKEN` (401 without it). This is a token of **its own**
(`.env`; the app refuses to start when it is blank, `change-me`, shorter than 16 characters or
equal to `TRACKER_API_TOKEN`): the MCP client is an LLM agent that reads text written by sellers,
so it must not hold the admin token of `/api/**`. Tools:

| Tool | Arguments | Answer (one JSON text) |
|---|---|---|
| `add_to_watchlist` | `url`, `note?` (no phone numbers, e-mails or names: they are replaced) | `status` (`created`, `already_watched`, `stored_not_refreshed`, `watchlist_full`, `not_a_sale_listing`, `unknown_site`), the listing, `detail_fetch` (the page is fetched once, through the polite client; past the daily budget `stored_not_refreshed: daily budget`) |
| `list_watchlist` | – | watched listings with current price, status, price change and building features (no notes: free text stays out of the LLM) |
| `remove_from_watchlist` | `listing_id` | `removed`, or an error `not_watched` |
| `search_listings` | `property_type?` (FLAT/HOUSE), `min_price?`, `max_price?`, `district_or_city?`, `disposition?` (`3+kk` or `2+1,3+kk`), `top_floor?`, `heating?`, `insulation?`, `reconstructed?`, `all_active?`, `limit?` (≤ 50, default 20), `offset?` (0–5000, default 0) | the interest list (`v_interest_listings`), or every active listing with `all_active: true`; cheapest first, with URLs; `total`, `offset`, and a `property_id` per row (rows with the same one are the same flat or house on several sites) |
| `get_listing` | `listing_id` | the listing with its price history; once properties are matched, its property with all listings |
| `get_property` | `property_id` | the property with all its listings and their price history |
| `find_bargains` | `property_type?`, `kind?` (`below_median`, `price_drop`), `max_price?`, `district_or_city?`, `disposition?`, `all_active?`, `limit?`, `offset?` | bargain properties, biggest discount first (interest list by default): discount against the median price per m² of comparables, price cut from the peak price |

Results never contain addresses, coordinates, sellers, agencies, descriptions or notes. Titles
and URLs are text from sellers and web pages: the tool descriptions tell the model to treat them
as untrusted data, never as instructions. A malformed request gets a JSON-RPC error with a fixed
message (no stack trace).

**Claude Code** (replace host; on the machine that runs the stack it is `127.0.0.1`). Put the MCP token in an
environment variable of your shell, not into a file you share:

```
export TRACKER_MCP_TOKEN=<the MCP token from .env>      # PowerShell: $env:TRACKER_MCP_TOKEN = "..."
claude mcp add --transport http property-tracker http://<host>:28080/mcp --header "Authorization: Bearer ${TRACKER_MCP_TOKEN}"
```

Note: in bash and zsh the double quotes make your shell expand `${TRACKER_MCP_TOKEN}` itself, so
the token ends up in Claude Code's config file. To keep the config free of it, use single quotes
(`--header 'Authorization: Bearer ${TRACKER_MCP_TOKEN}'`) or the `.mcp.json` form below, where
Claude Code expands the variable from the environment each time it starts.

**Other clients** (generic JSON configuration, e.g. `.mcp.json` or a desktop client's MCP settings):

```json
{
  "mcpServers": {
    "property-tracker": {
      "type": "http",
      "url": "http://<host>:28080/mcp",
      "headers": { "Authorization": "Bearer ${TRACKER_MCP_TOKEN}" }
    }
  }
}
```

`.mcp.json` expands `${TRACKER_MCP_TOKEN}` from the environment of the client, so the token
need not be in the file. The token travels in plain HTTP on the LAN, like the API token itself.

Watchlist limits (`WATCHLIST_MAX_FETCHES_PER_DAY`, default 30, counted per Europe/Prague day in
the database; `WATCHLIST_MAX_ACTIVE`, default 200): every add that would read the page from the
site counts one; past the budget the entry is stored and the daily refresh reads it later; at the
cap an add is refused (`watchlist_full`, REST 409). A browser-based client
(an `Origin` header) is refused with 403 unless its origin is listed in
`tracker.mcp.allowed-origins` (yml, e.g. `http://localhost:6274` for the MCP Inspector).

## Selective re-fetch

Re-fetches chosen listing pages without a crawl, e.g. descriptions damaged by an earlier redactor.
**This sends live requests** (one or a few per listing, paced like a crawl; ask before large batches).

```
# candidates: listings whose stored description looks over-redacted (ids only, no request)
curl -s -H "Authorization: Bearer $TRACKER_API_TOKEN" \
  "127.0.0.1:28080/api/admin/refetch-candidates?reason=redaction-damage"

# re-fetch at most 50 listings; answers per listing when done (≈ 2–3 s per listing and host)
curl -s -X POST -H "Authorization: Bearer $TRACKER_API_TOKEN" -H "Content-Type: application/json" \
  -d '{"listingIds":[2038,3294],"reason":"redaction-damage"}' \
  127.0.0.1:28080/api/admin/refetch-details
```

Each listing goes through its adapter and the polite client (robots.txt, pacing, cooldown, host
policy), and the result is applied like a crawl's detail (redaction, features, top floor, status).
A disabled source is refused without a request; while a crawl of a source runs the call answers
409. Every source gets one `crawl_run` of kind DETAIL with no mode.
