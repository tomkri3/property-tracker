# Running the stack on a Linux host (e.g. a Kubuntu VM on a NAS)

The repo is cloned on the host. The scraper image is pulled from
`ghcr.io/tomkri3/property-tracker` (built by `.github/workflows/image.yml` on every push to
`main` that touches the app; tags `latest` and `sha-<short>`). `deploy/linux-host/compose.override.yaml`
is layered over the root `docker-compose.yml`, so there is one source of truth. It
- replaces `build:` with the pulled image (`pull_policy: always`; pin a build with
  `TRACKER_IMAGE_TAG=sha-abc1234` in `.env`),
- replaces the named volume `pgdata` and `./backups` with bind mounts in the data directory.

Needs Docker Engine 25+ with Compose 2.24+ (`!reset` in the override). Layout (user `me`):
```
~/property-tracker/
  repo/      git clone (code, compose files, db/init, backup, metabase)
  .env       secrets, NOT in git, one level above the clone
  pgdata/    Postgres data (bind mount, uid 999)
  backups/   daily pg_dump files of tracker and metabase (written by the backup service as root)
```

## 1. Host preparation
1. Docker Engine and the compose plugin from Docker's official apt repository
   (https://docs.docker.com/engine/install/ubuntu/), then `sudo usermod -aG docker $USER` and log in again.
   Check `docker compose version`.
2. SSH: `sudo apt install openssh-server`; copy your key (`ssh-copy-id me@<host-ip>`), then set
   `PasswordAuthentication no` in `/etc/ssh/sshd_config.d/10-keys.conf` and `sudo systemctl reload ssh`.
3. Give the host a fixed IP or DHCP reservation. In the NAS hypervisor, set the VM to start on boot.
   Docker starts on boot and restarts the containers (`restart: unless-stopped` is set).
4. Set the VM's time zone if you like; the services use Europe/Prague themselves.

## 2. Clone and configure
```
mkdir -p ~/property-tracker/pgdata ~/property-tracker/backups && cd ~/property-tracker
git clone https://github.com/tomkri3/property-tracker.git repo     # public, no credentials
sudo chown 999:999 pgdata && sudo chmod 700 pgdata                  # postgres in the container is uid 999
cp repo/.env.example .env && chmod 600 .env
```
- The app container (uid 10001) writes no files; Metabase keeps its state in Postgres (database
  `metabase`, see `db/init/roles.bash`), so neither needs a directory. The `backup` container runs as
  root (dumps are mode 600, owned by root; use `sudo` to copy them).
- Edit `.env` (secrets: `python3 -c "import secrets; print(secrets.token_urlsafe(32))"`; rules in
  `docs/DEPLOY.md` section 2). Changes against the defaults:
  ```
  BIND_ADDRESS=0.0.0.0              # app (28080) and Metabase (23000) on the LAN
  DB_BIND_ADDRESS=127.0.0.1         # keep: Postgres stays local (SSH tunnel for SQL)
  WEB_BASE_URL=http://<HOST-IP>:28080
  TRACKER_DATA_DIR=/home/me/property-tracker   # absolute path (default ".." = above the clone)
  # TRACKER_IMAGE_TAG=latest                   # or sha-<short> to pin
  ```
  Leave `COMPOSE_PROJECT_NAME` unset. Plain HTTP on the LAN: see `docs/DEPLOY.md` section 3.
- Make plain `docker compose` use the override too. Add this line to `.env`:
  ```
  COMPOSE_FILE=docker-compose.yml:deploy/linux-host/compose.override.yaml
  ```
  Without it, a `docker compose` run in `repo/` recreates `db` from the base file on an empty named
  volume instead of the bind-mounted `pgdata`. Then link the file into the clone, so Compose and
  `metabase/verify.py` (which read `repo/.env`) pick it up. `repo/.env` is git-ignored:
  ```
  ln -s ../.env ~/property-tracker/repo/.env
  ```
- Check the file (prints no values):
  ```
  cd repo
  python3 -I tools/check_env_keys.py --env ../.env
  python3 -I tools/check_env_secrets.py --env ../.env
  ```
- The GHCR package must be public (GitHub > the package > Package settings), or run
  `docker login ghcr.io` with a read-only token on the host.

Shortcut for the commands below (run from `repo/`). With `COMPOSE_FILE` set as above, plain
`docker compose ...` in `repo/` is equivalent, so this helper is optional:
```
dc() { docker compose --env-file ../.env -f docker-compose.yml -f deploy/linux-host/compose.override.yaml "$@"; }
```
When you pipe a heredoc script into `ssh host bash -s`, `docker compose exec -T` reads stdin and
swallows the rest of the script. Add `</dev/null` to exec commands that do not need input.

## 3. First start (fresh install)
```
dc up -d              # always all services, never a list without backup
dc ps                 # wait until db, scraper, metabase are healthy (Metabase takes ~4 min)
dc --profile tools run --rm metabase-provision    # right away: until an admin exists anyone on the LAN can claim Metabase
```
Then `docs/DEPLOY.md` section 4 steps 3-5 (`metabase/verify.py`, the one-off
`match-properties?full=true`). Run the verify script from `repo/`: `python3 -I metabase/verify.py`
(Ubuntu has `python3`, not `python`). Web UI `http://<HOST-IP>:28080/`, Metabase `http://<HOST-IP>:23000/`.
When moving the old data, do section 4 instead of a fresh start's data steps.

## 4. Moving the data from the old PC
Both databases live in the same Postgres: `tracker` (listings, history) and `metabase` (dashboards,
saved questions). Move both. Keep the same `POSTGRES_DB`, `POSTGRES_USER`, `TRACKER_HASH_SALT` and
`MB_ENCRYPTION_SECRET_KEY` as on the old PC; the other secrets may differ.

1. Old PC, stack running: `docker compose exec backup bash /backup/backup.sh --once`, then take the
   newest `tracker-<ts>.dump` and `metabase-<ts>.dump` from `backups/`.
2. Copy them over: `scp backups/tracker-<ts>.dump backups/metabase-<ts>.dump me@<HOST-IP>:~/property-tracker/backups/`
3. On the host, start only the database (roles and empty databases come from `db/init`):
   `dc up -d db`
4. Restore as the superuser, `tracker` first, then `metabase`:
   ```
   dc exec db sh -c 'dropdb -U "$POSTGRES_USER" --if-exists "$POSTGRES_DB" && createdb -U "$POSTGRES_USER" -T template0 "$POSTGRES_DB"'
   dc exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --exit-on-error' < ../backups/tracker-<ts>.dump
   dc exec db sh -c 'dropdb -U "$POSTGRES_USER" --if-exists metabase && createdb -U "$POSTGRES_USER" -T template0 -O metabase_app metabase'
   dc exec -T db sh -c 'pg_restore -U "$POSTGRES_USER" -d metabase --exit-on-error' < ../backups/metabase-<ts>.dump
   dc exec db bash /tracker-db/migrate-roles.sh     # re-applies passwords, owners, grants; must end "tracker=0 metabase=0"
   ```
   (The `$VARS` inside `sh -c '...'` are the container's own; nothing secret is printed. If the
   `backups/` files are root-only, prefix the redirect source with `sudo cat ... |` instead.)
5. `dc up -d`. Flyway sees the restored history and migrates only what is new. Check `dc ps`, the
   web UI and Metabase. Re-run `dc --profile tools run --rm metabase-provision` if `WEB_BASE_URL`
   changed (it is idempotent).
6. **Only one crawler may hit the sites.** After the first good run here, on the OLD PC set
   `CRAWL_SCHEDULE_ENABLED=false` in its `.env` and run `docker compose up -d --no-deps scraper`, or
   `docker compose stop` the whole old stack (keep its volume for a while as a fallback). The dumps
   are a snapshot: what the old PC crawls after the dump is not here, and until this step both
   crawl on schedule, so do it promptly.

## 5. Updating (manual)
```
~/property-tracker/repo/deploy/linux-host/update.sh
```
`git pull --ff-only`, pulls the images, `up -d` (recreates only what changed), prunes unused images
older than 7 days, shows the status. Idempotent; prints no secrets. `.env` is read from `../.env`
(override with `ENV_FILE=...`). Roll back an image: `TRACKER_IMAGE_TAG=sha-<old>` in `.env`, rerun.
No timer or cron is set up on purpose.

## 6. Backups
The `backup` service writes `<db>-<ts>.dump` into `backups/` every day (07:30, 14 days kept; see
`docs/DEPLOY.md` section 6). They sit on the same virtual disk as `pgdata`: also copy them off the
VM and the NAS pool (e.g. a TrueNAS replication or Cloud Sync task, or `rsync` to another machine),
and snapshot the VM disk.
