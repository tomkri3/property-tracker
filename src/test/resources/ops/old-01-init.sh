#!/bin/bash
# FROZEN after wave 0 (package 0A). Runs once, on the first start of an empty pgdata volume
# (docker-entrypoint-initdb.d), as the superuser POSTGRES_USER.
#  - database "metabase" for Metabase's own settings (not readable by tracker_ro)
#  - role "tracker_ro" (password TRACKER_RO_PASSWORD): SELECT on every current and future table
#    and view in schema public of POSTGRES_DB, read-only by default, nothing else
# The postgis extension itself is created by Flyway V1.
set -euo pipefail

: "${TRACKER_RO_PASSWORD:?TRACKER_RO_PASSWORD must be set}"

psql -v ON_ERROR_STOP=1 --no-psqlrc --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  --set app_user="$POSTGRES_USER" --set app_db="$POSTGRES_DB" <<'EOSQL'
\getenv ro_password TRACKER_RO_PASSWORD

create database metabase owner :"app_user";
revoke all on database metabase from public;

create role tracker_ro login password :'ro_password';
alter role tracker_ro set default_transaction_read_only = on;

revoke all on database :"app_db" from public;
grant connect, temporary on database :"app_db" to :"app_user";
grant connect on database :"app_db" to tracker_ro;
grant usage on schema public to tracker_ro;
grant select on all tables in schema public to tracker_ro;
alter default privileges for role :"app_user" in schema public grant select on tables to tracker_ro;
EOSQL

echo "01-init.sh: created database metabase and role tracker_ro"
