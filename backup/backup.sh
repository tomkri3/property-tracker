#!/bin/bash
# Daily pg_dump of the tracker and metabase databases (compose service "backup").
#   backup.sh          on start: dump at once if a round is due (missing dumps, or none since the
#                      last BACKUP_TIME); then daily at BACKUP_TIME (local time, TZ). A database whose
#                      dump failed is retried alone every BACKUP_RETRY_SECONDS (1 h) until it
#                      succeeds or the next daily round comes.
#   backup.sh --once   dump now and exit (docker compose exec backup bash /backup/backup.sh --once)
#   backup.sh --check  healthcheck: exit 1 unless every database has a dump younger than
#                      BACKUP_MAX_AGE_HOURS (26)
#   backup.sh --due    exit 0 if a round is due now, else 1 (diagnostics, tests)
#   backup.sh --next   print the next daily run (diagnostics, tests)
# Files: $BACKUP_DIR/<db>-YYYYmmdd-HHMMSS.dump (pg_dump -Fc; restore with pg_restore), written with
# umask 077 to a .partial file first. A database's dumps older than BACKUP_KEEP_DAYS days are
# deleted right after a successful dump of that database (never while its dumps keep failing).
# A .partial file left by an interrupted dump is deleted (all of them at start, else when untouched
# for an hour); a stop (TERM) during a dump ends pg_dump and deletes its .partial file.
# BACKUP_TIME is DST-safe: a local time the clock change skips (02:30 on the last Sunday of March in
# Europe/Prague) runs an hour later that day, and a daily round runs only when it is due, so the
# loop never dumps twice for one BACKUP_TIME. Every wait is at least BACKUP_MIN_SLEEP_SECONDS (60).
# Connection: PGHOST, PGPORT, PGUSER, PGPASSWORD, PGDATABASE from the environment. Compose uses the
# read-only role tracker_backup (pg_read_all_data), never the superuser.
set -uo pipefail

BACKUP_TIME="${BACKUP_TIME:-07:30}"
BACKUP_KEEP_DAYS="${BACKUP_KEEP_DAYS:-14}"
BACKUP_DIR="${BACKUP_DIR:-/backups}"
BACKUP_MAX_AGE_HOURS="${BACKUP_MAX_AGE_HOURS:-26}"
BACKUP_RETRY_SECONDS="${BACKUP_RETRY_SECONDS:-3600}"
BACKUP_MIN_SLEEP_SECONDS="${BACKUP_MIN_SLEEP_SECONDS:-60}"
PARTIAL_MAX_AGE_MINUTES=60
DATABASES=("${PGDATABASE:?PGDATABASE must be set}" metabase)

if [[ ! "$BACKUP_TIME" =~ ^([01][0-9]|2[0-3]):[0-5][0-9]$ ]]; then
  echo "backup: BACKUP_TIME must be HH:MM, got '$BACKUP_TIME'" >&2
  exit 2
fi
for v in BACKUP_KEEP_DAYS BACKUP_MAX_AGE_HOURS BACKUP_RETRY_SECONDS BACKUP_MIN_SLEEP_SECONDS; do
  if [[ ! "${!v}" =~ ^[1-9][0-9]*$ ]]; then
    echo "backup: $v must be a positive integer, got '${!v}'" >&2
    exit 2
  fi
done

umask 077

log() {
  echo "$(date '+%Y-%m-%dT%H:%M:%S%z') backup: $*"
}

# Epoch seconds of the newest complete dump of database $1, or 0 if there is none.
newest_dump() {
  local newest
  newest="$(find "$BACKUP_DIR" -maxdepth 1 -type f -name "$1-*.dump" -printf '%T@\n' 2>/dev/null \
    | sort -n | tail -n 1)"
  newest="${newest%%.*}"
  echo "${newest:-0}"
}

# The oldest of the databases' newest dumps (0 if one has none): how fresh the last full round is.
oldest_newest_dump() {
  local db t oldest=""
  for db in "${DATABASES[@]}"; do
    t="$(newest_dump "$db")"
    if [[ -z "$oldest" ]] || (( t < oldest )); then
      oldest="$t"
    fi
  done
  echo "${oldest:-0}"
}

# Epoch seconds of BACKUP_TIME on day $1 ("today", "tomorrow", "yesterday"). DST-safe: when the
# clock change skips that local time, the same minute one, two or three hours later that day is
# used (GNU date refuses a time that does not exist). Prints nothing and fails if none exists.
scheduled_on() {
  local day hh mm i t
  day="$(date -d "$1 12:00" +%F)" || return 1
  hh=$((10#${BACKUP_TIME%%:*}))
  mm="${BACKUP_TIME##*:}"
  for ((i = 0; i <= 3 && hh + i <= 23; i++)); do
    if t="$(date -d "$day $(printf '%02d' $((hh + i))):$mm" +%s 2> /dev/null)" && [[ -n "$t" ]]
    then
      echo "$t"
      return 0
    fi
  done
  return 1
}

# Epoch seconds of the latest BACKUP_TIME that is not in the future (0 if none can be computed).
last_scheduled() {
  local now t
  now="$(date +%s)"
  t="$(scheduled_on today)"
  if [[ -z "$t" ]] || (( t > now )); then
    t="$(scheduled_on yesterday)"
  fi
  echo "${t:-0}"
}

# Epoch seconds of the next BACKUP_TIME after now; fails if none can be computed.
next_run() {
  local now t
  now="$(date +%s)"
  t="$(scheduled_on today)"
  if [[ -z "$t" ]] || (( t <= now )); then
    t="$(scheduled_on tomorrow)"
  fi
  [[ -n "$t" ]] && echo "$t"
}

# True if a round is due: a database has no dump, or none since the last BACKUP_TIME.
is_due() {
  (( $(oldest_newest_dump) < $(last_scheduled) ))
}

check() {
  local db t age max=$((BACKUP_MAX_AGE_HOURS * 3600)) now failed=0
  now="$(date +%s)"
  for db in "${DATABASES[@]}"; do
    t="$(newest_dump "$db")"
    if [[ "$t" == "0" ]]; then
      echo "backup: no dump of $db in $BACKUP_DIR"
      failed=1
      continue
    fi
    age=$((now - t))
    if (( age > max )); then
      echo "backup: newest dump of $db is $((age / 3600)) h old (limit ${BACKUP_MAX_AGE_HOURS} h)"
      failed=1
    else
      echo "backup: newest dump of $db is $((age / 60)) min old"
    fi
  done
  return $failed
}

# Deletes .partial files of interrupted dumps: those untouched for $1 minutes (0 = all). A running
# dump keeps writing its file, so it is never this old.
clean_partials() {
  local age=()
  if (( $1 > 0 )); then
    age=(-mmin +"$1")
  fi
  find "$BACKUP_DIR" -maxdepth 1 -type f -name '.*.dump.partial' "${age[@]}" -print -delete \
    | sed 's/^/backup: deleted the leftover /'
}

# Deletes the dumps of database $1 older than BACKUP_KEEP_DAYS (after a successful dump of it).
retention() {
  find "$BACKUP_DIR" -maxdepth 1 -type f -name "$1-*.dump" -mmin +$((BACKUP_KEEP_DAYS * 1440)) \
    -print -delete | sed 's/^/backup: deleted /'
}

dump_pid=""
current_partial=""
sleep_pid=""

# Dumps database $1 with timestamp $2; 0 on success. pg_dump runs in the background and is waited
# for, so a TERM is handled at once (stop) instead of after the dump.
dump_one() {
  local db="$1" ts="$2" ok=1
  current_partial="$BACKUP_DIR/.${db}-${ts}.dump.partial"
  pg_dump --format=custom --no-password --dbname="$db" --file="$current_partial" &
  dump_pid=$!
  if wait "$dump_pid" && mv "$current_partial" "$BACKUP_DIR/${db}-${ts}.dump"; then
    log "wrote ${db}-${ts}.dump ($(stat -c %s "$BACKUP_DIR/${db}-${ts}.dump") bytes)"
    ok=0
  else
    rm -f "$current_partial"
    log "FAILED to dump $db"
  fi
  dump_pid=""
  current_partial=""
  return $ok
}

# Dumps the databases given, each followed by its own retention; sets failed_dbs to those that
# failed and returns 1 if there are any.
failed_dbs=()
dump_dbs() {
  local ts db
  failed_dbs=()
  clean_partials "$PARTIAL_MAX_AGE_MINUTES"
  ts="$(date '+%Y%m%d-%H%M%S')"
  for db in "$@"; do
    if dump_one "$db" "$ts"; then
      retention "$db"
    else
      failed_dbs+=("$db")
    fi
  done
  (( ${#failed_dbs[@]} == 0 ))
}

stop() {
  log "stopping"
  if [[ -n "$dump_pid" ]]; then
    kill "$dump_pid" 2> /dev/null
    wait "$dump_pid" 2> /dev/null
  fi
  if [[ -n "$current_partial" ]]; then
    rm -f "$current_partial"
  fi
  if [[ -n "$sleep_pid" ]]; then
    kill "$sleep_pid" 2> /dev/null
  fi
  exit "${1:-0}"
}

case "${1:-}" in
  --check)
    check
    exit $?
    ;;
  --due)
    is_due
    exit $?
    ;;
  --next)
    if next="$(next_run)"; then
      date -d "@$next" '+%Y-%m-%d %H:%M %Z'
      exit 0
    fi
    exit 1
    ;;
  --once)
    mkdir -p "$BACKUP_DIR"
    trap 'stop 143' TERM
    trap 'stop 130' INT
    dump_dbs "${DATABASES[@]}"
    exit $?
    ;;
  "") ;;
  *)
    echo "backup: unknown option '$1' (--once, --check, --due, --next)" >&2
    exit 2
    ;;
esac

mkdir -p "$BACKUP_DIR"
trap 'stop 0' TERM INT
# no dump of this container runs yet: every .partial file is a leftover of a stopped one
clean_partials 0

# Dumps the databases given; those that fail are retried alone (pending).
pending=()
run() {
  if dump_dbs "$@"; then
    pending=()
  else
    pending=("${failed_dbs[@]}")
    log "dump failed for: ${pending[*]}; retrying only those in ${BACKUP_RETRY_SECONDS} s"
  fi
}

log "daily at $BACKUP_TIME ($(date +%Z)), keeping $BACKUP_KEEP_DAYS days, databases: ${DATABASES[*]}"
if is_due; then
  log "a round is due (no complete dump since the last $BACKUP_TIME): dumping now"
  run "${DATABASES[@]}"
fi
while true; do
  now="$(date +%s)"
  if ! next="$(next_run)"; then
    next=$((now + 86400))
    log "cannot compute the next $BACKUP_TIME; trying again in 24 h"
  fi
  if (( ${#pending[@]} > 0 && now + BACKUP_RETRY_SECONDS < next )); then
    wake=$((now + BACKUP_RETRY_SECONDS))
    what=retry
    log "retry of ${pending[*]} at $(date -d "@$wake" '+%Y-%m-%d %H:%M:%S')"
  else
    wake="$next"
    what=round
    log "next run $(date -d "@$next" '+%Y-%m-%d %H:%M %Z')"
  fi
  wait_seconds=$((wake - now))
  if (( wait_seconds < BACKUP_MIN_SLEEP_SECONDS )); then
    wait_seconds="$BACKUP_MIN_SLEEP_SECONDS"
  fi
  sleep "$wait_seconds" &
  sleep_pid=$!
  wait "$sleep_pid"
  sleep_pid=""
  if [[ "$what" == retry ]]; then
    run "${pending[@]}"
  elif is_due; then
    run "${DATABASES[@]}"
  else
    # a wake-up before the next BACKUP_TIME (a clock step): never a second round for one time
    log "no round due (every database was dumped since the last $BACKUP_TIME)"
  fi
done
