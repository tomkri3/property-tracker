#!/bin/bash
# Database roles of the stack. Idempotent: creates what is missing, fixes what is not as below,
# and can run any number of times, also while the app and Metabase are connected.
#   fresh install:    db/init/01-init.sh runs it on the first start of an empty pgdata volume
#   existing install: db/migrate-roles.sh runs it (docker compose exec db bash /tracker-db/migrate-roles.sh)
# The entrypoint ignores this file (it runs only *.sh and *.sql files of docker-entrypoint-initdb.d).
#
# Roles (none is a superuser; POSTGRES_USER stays the superuser, for init and admin work only):
#   tracker_app     owns every tracker object in schema public (tables, sequences, views, functions,
#                   types, flyway_schema_history); the app and Flyway connect as it
#   tracker_ro      read-only (default_transaction_read_only); SELECT on the tracker tables and
#                   views, also future ones (default privileges FOR ROLE tracker_app); Metabase's
#                   data connection
#   metabase_app    owns the database "metabase" and everything in it (Metabase's own settings)
#   tracker_backup  read-only; pg_read_all_data and CONNECT on both databases, for pg_dump; reads
#                   large objects too (lo_compat_privileges for its sessions, FIX-D)
# Passwords come from TRACKER_APP_PASSWORD, TRACKER_RO_PASSWORD, METABASE_DB_PASSWORD and
# TRACKER_BACKUP_PASSWORD and are set on every run (so a run also syncs a changed .env value).
# The postgis extension is created here (by the superuser): Flyway V1's "create extension if not
# exists postgis" is then a no-op, which tracker_app may run.
set -euo pipefail

: "${POSTGRES_USER:?POSTGRES_USER must be set}"
: "${POSTGRES_DB:?POSTGRES_DB must be set}"
for v in TRACKER_APP_PASSWORD TRACKER_RO_PASSWORD METABASE_DB_PASSWORD TRACKER_BACKUP_PASSWORD; do
  if [[ -z "${!v:-}" ]]; then
    echo "roles: $v must be set (see .env.example)" >&2
    exit 2
  fi
done

psql_su() {
  psql -v ON_ERROR_STOP=1 --no-psqlrc --quiet --username "$POSTGRES_USER" "$@"
}

# Object kinds for ALTER ... OWNER, by pg_class.relkind.
read -r -d '' RELKIND_SQL <<'EOSQL' || true
case c.relkind when 'v' then 'view' when 'm' then 'materialized view' when 'S' then 'sequence'
  when 'f' then 'foreign table' else 'table' end
EOSQL

# 1. Roles and the metabase database (connected to POSTGRES_DB).
psql_su --dbname "$POSTGRES_DB" <<'EOSQL'
\getenv app_password TRACKER_APP_PASSWORD
\getenv ro_password TRACKER_RO_PASSWORD
\getenv mb_password METABASE_DB_PASSWORD
\getenv backup_password TRACKER_BACKUP_PASSWORD
set lock_timeout = '30s';

select format('create role %I', r)
from unnest(array['tracker_app', 'tracker_ro', 'metabase_app', 'tracker_backup']) as r
where not exists (select 1 from pg_roles where rolname = r)
\gexec

alter role tracker_app with login nosuperuser nocreatedb nocreaterole noreplication nobypassrls
  password :'app_password';
alter role tracker_ro with login nosuperuser nocreatedb nocreaterole noreplication nobypassrls
  password :'ro_password';
alter role tracker_ro set default_transaction_read_only = on;
alter role metabase_app with login nosuperuser nocreatedb nocreaterole noreplication nobypassrls
  password :'mb_password';
alter role tracker_backup with login nosuperuser nocreatedb nocreaterole noreplication nobypassrls
  password :'backup_password';
alter role tracker_backup set default_transaction_read_only = on;
grant pg_read_all_data to tracker_backup;
-- pg_read_all_data does not cover large objects: pg_dump of a database with one owned by another
-- role (metabase_app owns Metabase's, section 3) failed with "permission denied for large object".
-- PostgreSQL 17 has no default privileges for large objects, so the backup role's sessions skip
-- the large-object privilege checks (lo_compat_privileges, superuser-only, applied at its login).
-- It affects large objects only; the role stays read-only by default (FIX-D).
alter role tracker_backup set lo_compat_privileges = on;

select 'create database metabase owner metabase_app'
where not exists (select 1 from pg_database where datname = 'metabase')
\gexec
alter database metabase owner to metabase_app;
revoke all on database metabase from public;
grant connect on database metabase to tracker_backup;
EOSQL

# 2. The tracker database: extension, privileges, ownership, default privileges.
psql_su --dbname "$POSTGRES_DB" --set app_db="$POSTGRES_DB" --set relkind_sql="$RELKIND_SQL" <<'EOSQL'
set lock_timeout = '30s';
create extension if not exists postgis;

revoke all on database :"app_db" from public;
grant connect, temporary on database :"app_db" to tracker_app;
grant connect on database :"app_db" to tracker_ro, tracker_backup;
grant usage, create on schema public to tracker_app;
grant usage on schema public to tracker_ro;

-- Every relation of schema public that is not part of an extension (postgis keeps its owner).
-- Sequences linked to a column move with their table. One statement each, so every lock is short.
select format('alter %s %s owner to tracker_app', :relkind_sql, c.oid::regclass)
from pg_class c
join pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public'
  and c.relkind in ('r', 'p', 'v', 'm', 'S', 'f')
  and c.relowner <> 'tracker_app'::regrole
  and not exists (select 1 from pg_depend d where d.classid = 'pg_class'::regclass
                  and d.objid = c.oid and d.deptype = 'e')
  and not (c.relkind = 'S' and exists (select 1 from pg_depend d
                  where d.classid = 'pg_class'::regclass and d.objid = c.oid
                  and d.refclassid = 'pg_class'::regclass and d.deptype in ('a', 'i')))
order by c.relkind = 'S', c.oid
\gexec

select format('alter %s %s owner to tracker_app',
              case p.prokind when 'p' then 'procedure' when 'a' then 'aggregate'
                else 'function' end, p.oid::regprocedure)
from pg_proc p
join pg_namespace n on n.oid = p.pronamespace
where n.nspname = 'public'
  and p.proowner <> 'tracker_app'::regrole
  and not exists (select 1 from pg_depend d where d.classid = 'pg_proc'::regclass
                  and d.objid = p.oid and d.deptype = 'e')
\gexec

select format('alter type %s owner to tracker_app', t.oid::regtype)
from pg_type t
join pg_namespace n on n.oid = t.typnamespace
where n.nspname = 'public'
  and t.typtype in ('c', 'd', 'e', 'r')
  and (t.typrelid = 0 or (select c.relkind from pg_class c where c.oid = t.typrelid) = 'c')
  and t.typowner <> 'tracker_app'::regrole
  and not exists (select 1 from pg_depend d where d.classid = 'pg_type'::regclass
                  and d.objid = t.oid and d.deptype = 'e')
\gexec

-- tracker_ro reads every table and view tracker_app creates from now on, and the current ones.
alter default privileges for role tracker_app in schema public grant select on tables to tracker_ro;
grant select on all tables in schema public to tracker_ro;
EOSQL

# 3. The metabase database: everything Metabase created as the superuser moves to metabase_app.
psql_su --dbname metabase --set relkind_sql="$RELKIND_SQL" <<'EOSQL'
set lock_timeout = '30s';
grant usage, create on schema public to metabase_app;

select format('alter schema %I owner to metabase_app', n.nspname)
from pg_namespace n
where n.nspname not in ('public', 'information_schema') and n.nspname not like 'pg\_%'
  and n.nspowner <> 'metabase_app'::regrole
  and not exists (select 1 from pg_depend d where d.classid = 'pg_namespace'::regclass
                  and d.objid = n.oid and d.deptype = 'e')
\gexec

select format('alter %s %s owner to metabase_app', :relkind_sql, c.oid::regclass)
from pg_class c
join pg_namespace n on n.oid = c.relnamespace
where n.nspname not in ('information_schema') and n.nspname not like 'pg\_%'
  and c.relkind in ('r', 'p', 'v', 'm', 'S', 'f')
  and c.relowner <> 'metabase_app'::regrole
  and not exists (select 1 from pg_depend d where d.classid = 'pg_class'::regclass
                  and d.objid = c.oid and d.deptype = 'e')
  and not (c.relkind = 'S' and exists (select 1 from pg_depend d
                  where d.classid = 'pg_class'::regclass and d.objid = c.oid
                  and d.refclassid = 'pg_class'::regclass and d.deptype in ('a', 'i')))
order by c.relkind = 'S', c.oid
\gexec

select format('alter %s %s owner to metabase_app',
              case p.prokind when 'p' then 'procedure' when 'a' then 'aggregate'
                else 'function' end, p.oid::regprocedure)
from pg_proc p
join pg_namespace n on n.oid = p.pronamespace
where n.nspname not in ('information_schema') and n.nspname not like 'pg\_%'
  and p.proowner <> 'metabase_app'::regrole
  and not exists (select 1 from pg_depend d where d.classid = 'pg_proc'::regclass
                  and d.objid = p.oid and d.deptype = 'e')
\gexec

select format('alter type %s owner to metabase_app', t.oid::regtype)
from pg_type t
join pg_namespace n on n.oid = t.typnamespace
where n.nspname not in ('information_schema') and n.nspname not like 'pg\_%'
  and t.typtype in ('c', 'd', 'e', 'r')
  and (t.typrelid = 0 or (select c.relkind from pg_class c where c.oid = t.typrelid) = 'c')
  and t.typowner <> 'metabase_app'::regrole
  and not exists (select 1 from pg_depend d where d.classid = 'pg_type'::regclass
                  and d.objid = t.oid and d.deptype = 'e')
\gexec

select format('alter large object %s owner to metabase_app', m.oid)
from pg_largeobject_metadata m
where m.lomowner <> 'metabase_app'::regrole
\gexec
EOSQL

# 4. Summary: objects not owned by their role (extension members excluded) must be 0.
left_tracker="$(psql_su --dbname "$POSTGRES_DB" --tuples-only --no-align <<'EOSQL'
select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public' and c.relkind in ('r', 'p', 'v', 'm', 'f')
  and c.relowner <> 'tracker_app'::regrole
  and not exists (select 1 from pg_depend d where d.classid = 'pg_class'::regclass
                  and d.objid = c.oid and d.deptype = 'e');
EOSQL
)"
left_metabase="$(psql_su --dbname metabase --tuples-only --no-align <<'EOSQL'
select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace
where n.nspname not in ('information_schema') and n.nspname not like 'pg\_%'
  and c.relkind in ('r', 'p', 'v', 'm', 'f') and c.relowner <> 'metabase_app'::regrole;
EOSQL
)"
echo "roles: tracker_app, tracker_ro, metabase_app, tracker_backup ready;" \
  "tables/views not owned by their role: tracker=${left_tracker} metabase=${left_metabase}"
if [[ "$left_tracker" != "0" || "$left_metabase" != "0" ]]; then
  echo "roles: some objects still have another owner (see above)" >&2
  exit 1
fi
