# Deploying the property tracker on a server

A checklist for an always-on machine (and for moving the current install). The stack is four
compose services: `db` (PostGIS), `scraper` (the app), `metabase` and `backup`.
Configuration lives in `.env`, which is git-ignored; start from `.env.example`.

Needs Docker Engine 25+ and Compose 2.24+. Older versions reject `start_interval` and the
`name:` interpolation.

> **Linux host (e.g. a VM on a NAS):** a setup with the prebuilt image from GHCR, data directories
> beside the clone, an update script and the data migration is in `deploy/linux-host/README.md`.
> There, `COMPOSE_FILE` in the host's `.env` keeps a plain `docker compose` in `repo/` on the override.

## 1. Checkout and compose project name
- The compose project is `property-tracker` unless `COMPOSE_PROJECT_NAME` is set in `.env`. Its
  volume is `property-tracker_pgdata`.
- **Every checkout that is not the live stack** must set its own name and ports. Otherwise a
  `docker compose up` there recreates the live containers with that checkout's code. For example:
  ```
  COMPOSE_PROJECT_NAME=property-tracker-dev
  DB_HOST_PORT=35432
  APP_HOST_PORT=38080
  METABASE_HOST_PORT=33000
  ```
- `docker compose -p <name>` overrides both.

## 2. Secrets
- Generate each value with:
  ```
  python -c "import secrets; print(secrets.token_urlsafe(32))"
  ```
- The secrets are `POSTGRES_PASSWORD`, `TRACKER_APP_PASSWORD`, `TRACKER_RO_PASSWORD`, `METABASE_DB_PASSWORD`, `TRACKER_BACKUP_PASSWORD`, `MB_ADMIN_PASSWORD`, `MB_ENCRYPTION_SECRET_KEY`, `TRACKER_API_TOKEN`, `TRACKER_MCP_TOKEN` (the MCP endpoint, its own token, never equal to the API token), `TRACKER_HASH_SALT` and `WEB_PASSWORD` (the web UI, since phase 2; at most 72 bytes, BCrypt's limit).
- `WEB_USERNAME` is the web UI's one user (not a secret, but required: compose refuses to start the
  scraper without it, and the app refuses a blank or `change-me` value).
- Each one must be:
  - at least 16 characters
  - not `change-me`
  - free of `$`
  - different from all the others
- Check `.env` before every start. Neither command prints a value.
  ```
  python -I tools/check_env_keys.py --env .env      # every key present
  python -I tools/check_env_secrets.py --env .env   # every secret real
  ```
- The scraper container has a memory limit of 1280 MB (`mem_limit` in `docker-compose.yml`; heap 75 %
  of it). Normal use is about 400 MB. A container that exceeds it is killed and restarted.
- The app refuses to start if the tokens (API and MCP, which must differ), the salt, `TRACKER_APP_PASSWORD` or `WEB_PASSWORD` is
  blank, `change-me` or shorter than 16 characters.
- **Never change these two:**
  - `TRACKER_HASH_SALT`: changing it breaks the bazos seller grouping.
  - `MB_ENCRYPTION_SECRET_KEY`: Metabase can no longer read its saved connections.
- Database passwords are applied when the volume is first created. Every run of
  `db/migrate-roles.sh` applies them again, so that is also how you rotate one (section 5).

## 3. Network: `BIND_ADDRESS` vs `DB_BIND_ADDRESS`
- `BIND_ADDRESS` is the interface for the app (`APP_HOST_PORT`) and Metabase (`METABASE_HOST_PORT`).
  - On the server, use its LAN or VPN address (e.g. Tailscale).
  - Never a public interface.
- `DB_BIND_ADDRESS` is the interface for Postgres (`DB_HOST_PORT`).
  - Keep it at `127.0.0.1` even when `BIND_ADDRESS` is a LAN address.
  - For SQL access from another machine, use an SSH tunnel:
    `ssh -L 25432:127.0.0.1:25432 server`. Connect as `tracker_ro`.
- No port is meant for the internet. Check the firewall: only the VPN/LAN may reach the app and
  Metabase ports.

### LAN access on a machine with a changing address (the current PC)
- The current PC uses `BIND_ADDRESS=0.0.0.0` (its Wi-Fi address comes from DHCP, so a fixed IP could
  stop matching) and `DB_BIND_ADDRESS=127.0.0.1`. From the LAN: Metabase
  `http://<LAN-IP>:23000`, the API `http://<LAN-IP>:28080` (`<LAN-IP>` is the PC's current address; `ipconfig` shows it).
- **Plain HTTP:** the Metabase password and the API token cross the LAN unencrypted. Use it only on a
  trusted network; put a VPN (e.g. Tailscale) or a TLS proxy in front for anything else.
- Access is protected only by the Metabase login, the web UI login (`WEB_USERNAME` /
  `WEB_PASSWORD`; other paths redirect to `/login`), the API token (`/api/**`) and the MCP token
  (`/mcp`, a token of its own that does not open `/api/**`); without the right token they answer
  401, and a web session never opens them. Anonymous requests create no session; a logged-in
  session lasts 12 h of inactivity. **Postgres is not exposed:** 25432 listens
  on 127.0.0.1 only.
- `0.0.0.0` listens on every network the machine joins. On Windows, Docker Desktop's inbound rule
  ("Docker Desktop Backend") admits the published ports on the Public profile from any address, so
  on a café Wi-Fi they are reachable too. To limit them to the local subnet (admin PowerShell; the
  owner's decision):
  ```
  New-NetFirewallRule -DisplayName "property-tracker LAN (Metabase 23000, API 28080)" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 23000,28080 -RemoteAddress LocalSubnet -Profile Any
  ```
  This narrows nothing while Docker's own rule allows any address; that rule must be narrowed as well,
  and Docker Desktop may restore it on an update. The simple fallback is `BIND_ADDRESS=127.0.0.1`
  and `docker compose up -d` when away from home.
- Check after any change: `netstat -ano | findstr "23000 28080 25432"` shows 23000 and 28080 on
  `0.0.0.0` and 25432 on `127.0.0.1` only; a connection to `<LAN IP>:25432` is refused.

## 4. First start (fresh volume)
1. Fill in `.env` and run both checks from section 2.
2. Start all four services:
   ```
   docker compose up -d --build
   ```
   - **Never pass a service list without `backup`.** The backup container was once missing for
     days because the stack had been started with an explicit list.
   - The scraper depends on `backup`, so `docker compose up -d scraper` starts it too.
3. **Run Metabase provisioning at once.** Until an admin exists, Metabase exposes its setup token,
   and anyone who can reach the port can claim the instance.
   ```
   docker compose --profile tools run --rm metabase-provision
   python -I metabase/verify.py
   ```
4. Group the listings into properties once (no requests; the crawls keep it current afterwards):
   `curl -s -X POST -H "Authorization: Bearer $TRACKER_API_TOKEN" "http://<BIND_ADDRESS>:<APP_HOST_PORT>/api/admin/match-properties?full=true"`.
   A second call must report `listingsMoved` and `matchesChanged` 0.
5. Check that all four services are healthy: `docker compose ps`.
   - `backup` turns healthy after its first dump. It dumps at once when no dump exists.
6. On the first start, `db/init/01-init.sh` (via `db/init/roles.bash`) creates the roles and the
   `metabase` database. Section 5 describes them.

## 5. Database roles
Nothing uses the superuser `POSTGRES_USER` except the db container itself (init and admin work).

| Role | Used by | Rights |
|---|---|---|
| `tracker_app` | the app and Flyway | owns every tracker table, sequence, view and `flyway_schema_history`; no superuser, cannot create databases or roles |
| `tracker_ro` | Metabase's data connection, ad-hoc SQL | read-only; SELECT on every tracker table and view, also future ones (default privileges `FOR ROLE tracker_app`) |
| `metabase_app` | Metabase's settings database | owns the database `metabase` and everything in it; no access to `tracker` |
| `tracker_backup` | the backup service | read-only, `pg_read_all_data`, CONNECT on both databases; reads large objects too (`lo_compat_privileges` for its sessions); can change no table |

**Why the backup uses `tracker_backup`:** it must read both databases.
- A read-only role with `pg_read_all_data` can dump both, and a leaked backup password cannot
  write or run server programs.
- The superuser could do both (`COPY … TO PROGRAM`).
- Restores still run as the superuser (section 6).
- `pg_read_all_data` does not cover large objects, and PostgreSQL 17 has no default privileges
  for them. A dump of a database with a large object of another role would fail, so the backup
  role's sessions skip the large-object privilege checks (`alter role tracker_backup set
  lo_compat_privileges = on`, in `db/init/roles.bash`). Neither app uses large objects today.
  An existing install gets the setting from one run of the role script (idempotent; open sessions
  keep working): `docker compose exec db bash /tracker-db/migrate-roles.sh` (Git Bash: prefix
  `MSYS_NO_PATHCONV=1`).

### A migration that needs a PostgreSQL extension
`tracker_app` runs Flyway but is no superuser and has no CREATE right on the database, so it
cannot create an extension (only postgis exists; `roles.bash` creates it as the superuser). For a
future migration that needs one (for example `pg_trgm`):
1. In the migration write `create extension if not exists pg_trgm;` (a no-op once it exists), and
   add the same line next to postgis in `db/init/roles.bash`, so a fresh volume gets it too.
2. **Before** deploying that version, create it as the superuser in the tracker database:
   ```
   docker compose exec db psql -U "$POSTGRES_USER" -d tracker -c "create extension if not exists pg_trgm"
   ```
   (In Git Bash prefix `MSYS_NO_PATHCONV=1`.) Otherwise Flyway fails at start with "permission
   denied to create extension" and the scraper stays down until it exists.
3. Deploy as usual (`docker compose up -d --build`); check `docker compose ps`.

### Moving an existing install (everything still owned by the superuser)
The script is idempotent. Sessions that are already open keep working. Each ownership change is a
short statement with a 30 s lock timeout; if one times out, run the script again.
1. Add `TRACKER_APP_PASSWORD`, `METABASE_DB_PASSWORD` and `TRACKER_BACKUP_PASSWORD` to `.env`.
   Generate them as in section 2, then run both checks.
2. Stop the app, so that no crawl writes during the move: `docker compose stop scraper`.
   - Check first that no run is in progress: `GET /api/admin/runs`.
3. Recreate `db` so it has the new variables and the `/tracker-db` mount. This is a short restart:
   ```
   docker compose up -d --no-deps db
   ```
4. Run the migration:
   ```
   docker compose exec db bash /tracker-db/migrate-roles.sh
   ```
   - In Git Bash, prefix the command with `MSYS_NO_PATHCONV=1`.
   - It ends with `tables/views not owned by their role: tracker=0 metabase=0`.
5. Bring up the rest, then check that everything is healthy:
   ```
   docker compose up -d --build
   docker compose ps
   ```
   - This recreates `metabase` (as `metabase_app`) and the scraper (as `tracker_app`; Flyway runs
     as `tracker_app`), and starts `backup` (as `tracker_backup`).
6. Check that no tracker table or view is still owned by the superuser:
   ```
   docker compose exec db psql -U "$POSTGRES_USER" -d tracker -c \
     "select pg_get_userbyid(relowner), count(*) from pg_class
      where relnamespace = 'public'::regnamespace and relkind in ('r','v') group by 1"
   ```
   - `tracker_app` holds them all except PostGIS's own `spatial_ref_sys` and its views.

## 6. Backups
- **What:** a daily `pg_dump -Fc` of `tracker` and `metabase` into `./backups`, written as
  `<db>-YYYYmmdd-HHMMSS.dump` with mode 600.
- **When:**
  - at `BACKUP_TIME` (07:30 Europe/Prague since the daily crawl schedule, so the dump holds that
    morning's crawl), only when a round is due
  - on start, when no complete round has run since the last `BACKUP_TIME` (or no dump exists)
  - after a failed dump, that database alone again every hour, until it succeeds or the next
    daily round
  - every wait is at least 60 s. A `BACKUP_TIME` the spring clock change skips (02:xx on the last
    Sunday of March) runs an hour later that day; `backup.sh --next` shows the next run.
- **Retention:** a database's dumps older than `BACKUP_KEEP_DAYS` (14) are deleted right after a
  successful dump of that database, never while its dumps keep failing.
- **Leftovers:** a `.partial` file of an interrupted dump is deleted when the service starts (or
  after an hour untouched). `docker compose stop` during a dump ends it at once and deletes its
  `.partial` file.
- **Health:** the compose healthcheck runs `backup.sh --check`. It is unhealthy when either
  database has no dump younger than 26 h. To check:
  ```
  docker compose ps backup                                    # "healthy"
  docker inspect --format '{{json .State.Health}}' property-tracker-backup-1
  docker compose exec backup bash /backup/backup.sh --check   # newest dump per database and its age
  docker compose logs --tail 20 backup
  ls -la backups/
  ```
- **Dump now:** `docker compose exec backup bash /backup/backup.sh --once`.
- **Off-site:** `./backups` is on the same disk as the database, so copy it elsewhere regularly
  (another machine or an external drive).
- **Test a restore now and then,** as the superuser, into a scratch database:
  ```
  docker compose exec db createdb -U "$POSTGRES_USER" -T template0 restore_test
  docker compose exec -T db pg_restore -U "$POSTGRES_USER" -d restore_test --no-owner < backups/tracker-<ts>.dump
  docker compose exec db psql -U "$POSTGRES_USER" -d restore_test -c "select count(*) from listing"
  docker compose exec db dropdb -U "$POSTGRES_USER" restore_test
  ```
  - A full restore of `tracker`: stop the scraper, drop and recreate the database as the
    superuser, then `pg_restore` (with owners) and re-run `db/migrate-roles.sh`.

## 7. The Postgres image
- `postgis/postgis:17-3.5` is a moving tag. The image on the current machine is
  **PostgreSQL 17.5** (`docker compose exec db postgres --version`), which lacks the fixes and
  security releases of 17.6 and later.
- A minor update needs no dump or restore; the data directory stays.
  1. Take a dump first.
  2. Update and check:
     ```
     docker compose exec backup bash /backup/backup.sh --once
     docker compose pull db backup
     docker compose up -d db backup
     docker compose exec db psql -U "$POSTGRES_USER" -c "select version()"
     ```
  3. Restart the scraper and Metabase if they do not reconnect by themselves:
     `docker compose restart scraper metabase`.
- Pinning a digest (`postgis/postgis:17-3.5@sha256:…`) makes the image reproducible. Update the
  digest on purpose when you bump.
- A major version (18) needs a dump and restore into a new volume; plan that separately.

## 8. Schedules and time zone
**Everything runs once a day** (the owner's rule since 2026-12-11; nothing every few hours).
`CRAWL_ZONE=Europe/Prague` is the zone of all crons:

| Local time | Job | Key (default) |
|---|---|---|
| 04:30 | FULL crawl of every enabled source (idnes, bezrealitky, RE/MAX, bazos), the sources in parallel, each host paced on its own; each run ends with its detail queue (up to `CRAWL_DETAIL_CAP_PER_RUN`, 300) and the property matching | `CRAWL_CRON="0 30 4 * * *"` |
| 05:45 | RE/MAX RECONCILE (reservations, sales), after its FULL run | `CRAWL_DAILY_CRON="0 45 5 * * *"` |
| 06:30 | watchlist refresh | `WATCHLIST_REFRESH_CRON="0 30 6 * * *"` |
| 07:30 | backup of both databases | `BACKUP_TIME=07:30` |
| 08:00 | Metabase schema sync and field-value scan of "Tracker" (set by `metabase-provision`) | `metabase/provision.py` |

- bazos has no NEWEST runs any more; it sweeps FULL once a day at 04:30. sreality stays disabled,
  `CRAWL_ON_STARTUP=false`. A tick that finds its source still busy is skipped (logged), not queued.
- The scraper logs each registration with its next fire time at start:
  `crawl schedule: source=… mode=… cron="…" zone=Europe/Prague next=…` and
  `watchlist refresh scheduled: … next=…`; `backup.sh --next` prints the backup's.
- Retries are not schedules: a failed backup dump is retried hourly until it succeeds
  (`BACKUP_RETRY_SECONDS`), and the HTTP client retries a failed request a few times.
- Keep every job out of 02:00–02:59. Prague skips that hour in spring and repeats it in autumn, so a
  02:30 job would not run and then run twice. `ScheduleDstTest` checks that every default cron
  fires exactly once on every day of 2027 and that the app has no fixed-rate jobs; `backup_test.sh`
  checks 07:30 on both clock-change days.
- **Expected traffic:** about 1,100–1,200 requests a day (700–800 before the plots): idnes ~125 list
  pages + 41 building-plot pages + new and missing details, bazos ~438 list pages + ~340 plot list
  pages + details (its request cap of 1200 per run leaves ~400 details a day until the
  never-fetched details are done; it was 600 before the plots), RE/MAX ~24 + 5 plot list pages +
  details + the RECONCILE pages, bezrealitky ~6 + 6 plot pages + details; plus one robots.txt per
  host and day.
- **Turn it off:** set `CRAWL_SCHEDULE_ENABLED=false` in `.env`, then recreate the scraper:
  `docker compose up -d --no-deps scraper`. (The backup keeps its own `BACKUP_TIME`.) A dev
  machine keeps it `false` and triggers runs through `POST /api/admin/crawl`.
- **Turn it on:** `CRAWL_SCHEDULE_ENABLED=true`, then `docker compose up -d --no-deps scraper`
  (and `docker compose up -d --no-deps backup` after a `BACKUP_TIME` change).
- The host clock must be synchronised (NTP). The containers use UTC internally; the zone comes
  from `CRAWL_ZONE`.

## 9. Traffic policy
- **Minimal traffic.** Everything goes through the polite client:
  - one request at a time per host name (http and https share the gap)
  - at least 2 s plus 0–1 s jitter between requests
  - a per-run request cap per source
  - robots.txt honoured
- Ask the owner before any large crawl, for example an idnes detail backfill (~3,000 requests),
  a one-off bazos FULL sweep (~435) or a more frequent schedule. The daily schedule (section 8,
  ~700–800 requests a day) was approved by the owner on 2026-12-11.
  - Raise `SOURCES_<CODE>_REQUEST_CAP` only for the one-off run, then remove it again.
- Before enabling a source, or after a site changes, read its robots.txt and terms again.
  - sreality stays off: its robots.txt and terms forbid crawling.
- A 403 or 429 blocks the host:
  - The run is FAILED, and every request to that host is refused without I/O until
    `Retry-After`, otherwise for 6 hours. This covers crawl runs, the watchlist refresher and
    admin calls.
  - The block lives in memory, so a restart of the scraper forgets it. Do not restart just to get
    around a block.
  - The log shows `blocked: no request to this host until …` and `refused without a request`.
- The User-Agent is an honest client name with no personal data (`CRAWL_USER_AGENT`).

## 10. Privacy maintenance
- Text is redacted before it is stored:
  - names, phone numbers and e-mails in titles, descriptions and payloads
  - phones and e-mails in addresses
  - URL slugs that contain a phone or e-mail
- After an update of the redactor, re-apply it to the stored rows. Running it a second time must
  change nothing. It makes no HTTP requests.
  ```
  curl -X POST -H "Authorization: Bearer $TRACKER_API_TOKEN" http://<BIND_ADDRESS>:<APP_HOST_PORT>/api/admin/redact-stored
  ```
- After an update of the redactor or of the building-feature extractor, run the redaction first and
  then reprocess the stored details, so the features are read from the redacted text. Neither makes
  HTTP requests, and neither undoes the other (`RedactAndReprocessIT`).
  ```
  curl -X POST -H "Authorization: Bearer $TRACKER_API_TOKEN" "http://<BIND_ADDRESS>:<APP_HOST_PORT>/api/admin/reprocess-details?source=all"
  ```
- Backup dumps taken before a redaction still hold the old text. Delete them once a fresh dump
  exists (section 6), and the off-site copies too.
- Descriptions are cut at 20,000 characters.

## 11. Routine checks
- `docker compose ps`: all four services are healthy.
- In Metabase, the "Crawl health" dashboard shows no FAILED runs. `GET /api/admin/runs` shows the
  same.
  - `store-failed` means the database failed during a run.
  - `source-blocked` means a 403 or 429.
- The backup check from section 6 passes, and there is a recent off-site copy.
- `python -I tools/check_env_secrets.py --env .env` passes after any `.env` change.
