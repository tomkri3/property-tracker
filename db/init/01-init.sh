#!/bin/bash
# Runs once, on the first start of an empty pgdata volume (docker-entrypoint-initdb.d), as the
# superuser POSTGRES_USER. Creates the roles tracker_app, tracker_ro, metabase_app and
# tracker_backup, the database "metabase" (owned by metabase_app) and the postgis extension; see
# roles.bash, which db/migrate-roles.sh also runs on an existing install.
set -euo pipefail

bash "$(dirname "${BASH_SOURCE[0]}")/roles.bash"
echo "01-init.sh: roles and database metabase created"
