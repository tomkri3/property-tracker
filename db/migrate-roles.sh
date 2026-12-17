#!/bin/bash
# Moves an existing install, where the app, Flyway, Metabase and the backup all used the superuser
# POSTGRES_USER, to the non-superuser roles of db/init/roles.bash. Idempotent; running sessions keep
# working (each ownership change is its own short statement, lock_timeout 30 s; a timeout stops
# the script with an error and it can simply be run again).
#
#   docker compose up -d db        # recreate db, so it has TRACKER_APP_PASSWORD, METABASE_DB_PASSWORD
#                                  # and TRACKER_BACKUP_PASSWORD from .env and the /tracker-db mount
#   docker compose exec db bash /tracker-db/migrate-roles.sh
#
# It creates the roles (or resets their passwords from .env), creates the postgis extension if
# missing, transfers every non-extension table, sequence, view, function and type of the tracker
# database (flyway_schema_history included) to tracker_app and the metabase database with all its
# objects to metabase_app, and sets the default privileges so tracker_ro can read every new view.
# Then recreate scraper, metabase and backup (docs/DEPLOY.md).
set -euo pipefail

bash "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/init/roles.bash"
echo "migrate-roles.sh: done; now recreate scraper, metabase and backup (docs/DEPLOY.md)"
