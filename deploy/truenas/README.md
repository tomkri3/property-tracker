# Running the stack on TrueNAS SCALE

The repo is cloned onto a dataset. The scraper image is pulled from
`ghcr.io/tomkri3/property-tracker` (built by `.github/workflows/image.yml` on every push to
`main` that touches the app, tags `latest` and `sha-<short>`). `deploy/truenas/compose.override.yaml`
is layered over the root `docker-compose.yml`, so there is one source of truth. It
- replaces `build:` with the pulled image (`pull_policy: always`; pin a build with
  `TRACKER_IMAGE_TAG=sha-abc1234` in `.env`),
- replaces the named volume `pgdata` and the `./backups` directory with bind mounts under the dataset.

Assumes TrueNAS SCALE 24.10 or newer (native Docker, `docker compose` v2). The version is not yet
confirmed, so check `docker compose version` (needs 2.24+; `!reset` in the override needs 2.24+ as well).

Resulting layout (pool name `tank` as an example):
```
/mnt/tank/apps/property-tracker/
  repo/        git clone (code, compose files, db/init, backup, metabase)
  .env         secrets, NOT in git, one level above the clone
  pgdata/      Postgres data (bind mount, uid 999)
  backups/     daily pg_dump files of tracker and metabase (written by the backup service as root)
```

## 1. Dataset and SSH
1. Storage: create a dataset `tank/apps/property-tracker` (default settings are fine; a
   record size of 16K suits Postgres but is optional). Add a snapshot task for it (e.g. daily,
   keep 14); a snapshot of `pgdata` taken while running is crash-consistent, the dumps in `backups/`
   are the real backups.
2. System > Services: enable SSH. Add your public key to your TrueNAS user (Credentials > Local
   Users > Edit > Authorized Keys), then disable password login in the SSH service settings.
3. The user needs Docker access (admin users have sudo; use `sudo docker ...` or `sudo -i`). The
   commands below assume a root shell for simplicity.

## 2. Clone and configure
```
cd /mnt/tank/apps/property-tracker
git clone https://github.com/tomkri3/property-tracker.git repo     # public repo, read-only, no credentials
mkdir -p pgdata backups
chown 999:999 pgdata            # postgres inside the container is uid 999
chmod 700 pgdata
cp repo/.env.example .env && chmod 600 .env
```
- The `app` container runs as uid 10001 but writes no files, so it needs no `chown`. Metabase keeps
  its state in Postgres (database `metabase`, see `db/init/roles.bash`), so it needs no volume.
  The `backup` container runs as root and creates its files with mode 600; `backups/` needs no `chown`.
- Edit `.env` (secrets: `python3 -c "import secrets; print(secrets.token_urlsafe(32))"`; rules in
  `docs/DEPLOY.md` section 2). Changes against the defaults:
  ```
  BIND_ADDRESS=0.0.0.0              # app (28080) and Metabase (23000) on the LAN
  DB_BIND_ADDRESS=127.0.0.1         # keep: Postgres stays local (SSH tunnel for SQL)
  WEB_BASE_URL=http://<NAS-IP>:28080
  TRACKER_DATA_DIR=/mnt/tank/apps/property-tracker   # absolute path of the dataset (default ".." = above the clone)
  # TRACKER_IMAGE_TAG=latest                          # or sha-<short> to pin
  ```
  Leave `COMPOSE_PROJECT_NAME` unset. Ports 28080, 23000 and 25432 do not collide with the
  TrueNAS UI (80/443). Give the NAS a fixed IP or DHCP reservation.
- Plain HTTP on the LAN, see `docs/DEPLOY.md` section 3.
- Check the file (prints no values):
  ```
  cd repo
  python3 -I tools/check_env_keys.py --env ../.env
  python3 -I tools/check_env_secrets.py --env ../.env
  ```

A shortcut for the commands below (run from `repo/`):
```
dc() { docker compose --env-file ../.env -f docker-compose.yml -f deploy/truenas/compose.override.yaml "$@"; }
```

## 3. First start (fresh install)
```
dc up -d              # always all services, never a list without backup
dc ps                 # wait until db, scraper, metabase are healthy (Metabase takes ~4 min)
dc --profile tools run --rm metabase-provision    # right away: until an admin exists anyone on the LAN can claim Metabase
```
Then see `docs/DEPLOY.md` section 4 (steps 3-5: `metabase/verify.py`, the one-off
`match-properties?full=true`). Web UI: `http://<NAS-IP>:28080/`, Metabase: `http://<NAS-IP>:23000/`.
Skip section 4 below when you start fresh; use it when moving the data from the old PC.

## 4. Moving the data from the old PC
Both databases live in the same Postgres: `tracker` (listings, history) and `metabase` (Metabase's
own settings, dashboards, saved questions). Move both. Keep the same `POSTGRES_DB`, `POSTGRES_USER`
and `MB_ENCRYPTION_SECRET_KEY` in the new `.env` as on the old PC (Metabase cannot read its saved
connections otherwise); the other secrets may differ.

1. On the old PC (stack still running), take fresh dumps as the read-only backup role:
   ```
   docker compose exec backup bash /backup/backup.sh --once
   ls backups/        # newest tracker-<ts>.dump and metabase-<ts>.dump
   ```
2. Copy them to the NAS (key-based):
   ```
   scp backups/tracker-<ts>.dump backups/metabase-<ts>.dump <user>@<NAS-IP>:/mnt/tank/apps/property-tracker/backups/
   ```
3. On the NAS, start only the database (roles and empty databases are created by `db/init`),
   keep everything else stopped:
   ```
   dc up -d db
   ```
4. Restore as the superuser, `tracker` first, then `metabase` (the dumps keep owners, the roles
   exist from step 3):
   ```
   dc exec db sh -c 'dropdb -U "$POSTGRES_USER" --if-exists "$POSTGRES_DB" && createdb -U "$POSTGRES_USER" -T template0 "$POSTGRES_DB"'
   dc exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --exit-on-error' < ../backups/tracker-<ts>.dump
   dc exec db sh -c 'dropdb -U "$POSTGRES_USER" --if-exists metabase && createdb -U "$POSTGRES_USER" -T template0 -O metabase_app metabase'
   dc exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d metabase --exit-on-error' < ../backups/metabase-<ts>.dump
   dc exec db bash /tracker-db/migrate-roles.sh     # re-applies passwords, ownership, grants (must end "tracker=0 metabase=0")
   ```
   (`$POSTGRES_USER` and `$POSTGRES_DB` inside `sh -c '...'` are the container's own variables;
   nothing secret is printed. `../backups` is the dataset's `backups/` directory.)
5. Start everything: `dc up -d`. Flyway sees the restored history and migrates only what is new.
   Check `dc ps`, log in to the web UI and Metabase. Re-run `dc --profile tools run --rm metabase-provision`
   once if `WEB_BASE_URL` changed (it is meant to be re-runnable; the property dashboards link to it).
6. **Only one crawler may hit the sites.** After the first good NAS run (a crawl finished, data
   visible), on the OLD PC set `CRAWL_SCHEDULE_ENABLED=false` in its `.env` and recreate the
   scraper: `docker compose up -d --no-deps scraper`. Better still, `docker compose stop`
   the old stack once you are satisfied (keep its volume for a while as a fallback). The data
   restored in step 4 is a snapshot: whatever the old PC crawls after the dump is not in the NAS
   database, and until step 6 both hosts crawl on schedule, so do it promptly.

## 5. Updating
```
/mnt/tank/apps/property-tracker/repo/deploy/truenas/update.sh
```
It runs `git pull --ff-only`, pulls the images, `up -d` (recreates only changed services), prunes
unused images older than 7 days and shows the status. Safe to run any time; prints no secrets.
`.env` is read from `../.env` (override with `ENV_FILE=...`). Roll back: set
`TRACKER_IMAGE_TAG=sha-<old>` in `.env` and rerun it (the git checkout can be reset with
`git checkout <commit>`, but then `git pull --ff-only` needs `git checkout main` first).

Optional: a cron job (System > Advanced > Cron Jobs, as root) running `update.sh` nightly gives
unattended updates. Watchtower is possible for the scraper image only, but it does not `git pull`, so
compose or `db/init` changes would not arrive; a label-based opt-in (`com.centurylinklabs.watchtower.enable`)
would have to be added to the override. Not set up here on purpose; `update.sh` is the supported path.

## 6. Backups
The `backup` service writes `<db>-<ts>.dump` into `backups/` on the dataset every day (07:30, 14
days kept; see `docs/DEPLOY.md` section 6). They sit on the same pool as `pgdata`, so also copy them
off the NAS (a TrueNAS replication or Cloud Sync task of `tank/apps/property-tracker/backups`).

## 7. Alternative: Apps > Install via YAML (custom app)
TrueNAS 24.10+ offers Apps > Discover Apps > Custom App > Install via YAML, which runs a compose
file as a TrueNAS-managed app. A file using `include:` could look like this:
```yaml
include:
  - path:
      - /mnt/tank/apps/property-tracker/repo/docker-compose.yml
      - /mnt/tank/apps/property-tracker/repo/deploy/truenas/compose.override.yaml
    env_file: /mnt/tank/apps/property-tracker/.env
```
**Untested and uncertain:** whether the TrueNAS YAML editor accepts `include:` and absolute host
paths outside its own app directory depends on the TrueNAS version (the app config is passed to
`docker compose`; newer releases validate it and some reject host paths or the `name:` key), and
managed apps are updated through the Apps UI rather than `update.sh`. The `.env` interpolation
(`${VAR:?...}`) must also work in that context. Treat the plain SSH + `update.sh` route above as
the supported one and try this only if you want the app in the TrueNAS UI.
