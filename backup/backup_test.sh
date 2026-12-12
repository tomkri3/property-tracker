#!/bin/bash
# Tests of backup.sh with a fake pg_dump; no database needed. Run on Linux (GNU date/find/stat):
#   bash backup/backup_test.sh            (BackupScriptIT runs it in the postgis image)
# Exit status 0 = all passed.
set -uo pipefail

SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/backup.sh"
WORK="$(mktemp -d)"
trap 'pkill -f "$WORK/bin/pg_dump" 2> /dev/null; rm -rf "$WORK"' EXIT
FAKE="$WORK/bin"
mkdir -p "$FAKE"

# A fake pg_dump: writes "dump" to --file; fails while $WORK/fail exists (then removes it if it
# contains "once") or while $WORK/fail-<db> exists; while $WORK/slow exists it writes part of the
# file and hangs for 30 s. Logs every call to $WORK/calls.
cat > "$FAKE/pg_dump" <<EOF
#!/bin/bash
echo "\$*" >> "$WORK/calls"
db=""
file=""
for a in "\$@"; do
  case "\$a" in
    --dbname=*) db="\${a#--dbname=}" ;;
    --file=*) file="\${a#--file=}" ;;
  esac
done
if [[ -e "$WORK/fail" ]]; then
  grep -q once "$WORK/fail" && rm -f "$WORK/fail"
  exit 1
fi
[[ -e "$WORK/fail-\$db" ]] && exit 1
if [[ -e "$WORK/slow" ]]; then
  echo part > "\$file"
  sleep 30
fi
echo dump > "\$file"
EOF
chmod +x "$FAKE/pg_dump"

export PATH="$FAKE:$PATH" PGDATABASE=tracker BACKUP_DIR="$WORK/backups" BACKUP_KEEP_DAYS=14
passed=0
failed=0

ok() {
  echo "ok   $1"
  passed=$((passed + 1))
}
fail() {
  echo "FAIL $1"
  failed=$((failed + 1))
}
expect() { # expect <description> <expected exit> <command...>
  local what="$1" want="$2"
  shift 2
  "$@" > "$WORK/out" 2>&1
  local got=$?
  if [[ "$got" == "$want" ]]; then ok "$what"; else fail "$what (exit $got, want $want)"; cat "$WORK/out"; fi
}
reset() {
  rm -rf "$BACKUP_DIR" "$WORK/calls" "$WORK/fail" "$WORK"/fail-* "$WORK/slow"
  mkdir -p "$BACKUP_DIR"
  touch "$WORK/calls"
}
dumps() { # dumps [db]
  find "$BACKUP_DIR" -maxdepth 1 -name "${1:-*}-*.dump" | wc -l
}
calls() { # calls <db>: pg_dump calls for that database
  grep -c -- "--dbname=$1 " "$WORK/calls"
}
wait_for() { # wait_for <seconds> <condition>: until the condition (evaluated each time) holds
  local i limit=$(($1 * 10))
  for ((i = 0; i < limit; i++)); do
    eval "$2" && return 0
    sleep 0.1
  done
  return 1
}
stop_loop() {
  kill "$1" 2> /dev/null
  wait "$1" 2> /dev/null
}

# --- --check (the compose healthcheck) ---------------------------------------------------------
reset
expect "check fails without dumps" 1 bash "$SCRIPT" --check
expect "once dumps both databases" 0 bash "$SCRIPT" --once
[[ "$(dumps)" == 2 ]] && ok "two dump files" || fail "two dump files (got $(dumps))"
mode="$(stat -c %a "$(find "$BACKUP_DIR" -name 'tracker-*.dump' | head -n 1)")"
[[ "$mode" == 600 ]] && ok "dumps are private (umask 077)" || fail "dump mode $mode"
expect "check passes with fresh dumps" 0 bash "$SCRIPT" --check
touch -d '-27 hours' "$BACKUP_DIR"/metabase-*.dump
expect "check fails when one database's newest dump is 27 h old" 1 bash "$SCRIPT" --check
touch -d '-25 hours' "$BACKUP_DIR"/*.dump
expect "check passes at 25 h" 0 bash "$SCRIPT" --check

# --- retention after a successful dump of the same database only -------------------------------
reset
touch -d '-20 days' "$BACKUP_DIR/tracker-20000101-030000.dump"
echo "x" > "$WORK/fail"
expect "a failed round exits non-zero" 1 bash "$SCRIPT" --once
[[ -e "$BACKUP_DIR/tracker-20000101-030000.dump" ]] && ok "no retention after a failure" \
  || fail "old dump deleted after a failure"
[[ -z "$(find "$BACKUP_DIR" -name '*.partial')" ]] && ok "no partial file left" || fail "partial left"
rm -f "$WORK/fail"
expect "a good round" 0 bash "$SCRIPT" --once
[[ ! -e "$BACKUP_DIR/tracker-20000101-030000.dump" ]] && ok "retention after success" \
  || fail "old dump kept after success"

# FIX-D: one database failing for good no longer blocks the other's retention
reset
touch -d '-20 days' "$BACKUP_DIR/tracker-20000101-030000.dump" \
  "$BACKUP_DIR/metabase-20000101-030000.dump"
touch "$WORK/fail-metabase"
expect "a round with one failed database exits non-zero" 1 bash "$SCRIPT" --once
[[ ! -e "$BACKUP_DIR/tracker-20000101-030000.dump" ]] \
  && ok "the dumped database's old dumps are deleted" || fail "old tracker dump kept"
[[ -e "$BACKUP_DIR/metabase-20000101-030000.dump" ]] \
  && ok "the failed database's old dumps are kept" || fail "old metabase dump deleted"

# --- leftover .partial files (FIX-D) -----------------------------------------------------------
reset
touch -d '-2 hours' "$BACKUP_DIR/.tracker-20000101-030000.dump.partial"
touch "$BACKUP_DIR/.metabase-20990101-030000.dump.partial"
bash "$SCRIPT" --once > /dev/null 2>&1
[[ ! -e "$BACKUP_DIR/.tracker-20000101-030000.dump.partial" ]] \
  && ok "a partial untouched for an hour is deleted" || fail "stale partial kept"
[[ -e "$BACKUP_DIR/.metabase-20990101-030000.dump.partial" ]] \
  && ok "a fresh partial (a dump in progress) is kept by --once" || fail "fresh partial deleted"
BACKUP_TIME="$(date -d '+2 hours' +%H:%M)" bash "$SCRIPT" > "$WORK/loop.log" 2>&1 &
pid=$!
if wait_for 5 '[[ ! -e "$BACKUP_DIR/.metabase-20990101-030000.dump.partial" ]]'; then
  ok "the loop deletes every partial at start"
else
  fail "partial kept at start"
  cat "$WORK/loop.log"
fi
stop_loop "$pid"

# FIX-D: a stop during a dump ends at once and leaves no partial file
reset
touch "$WORK/slow"
bash "$SCRIPT" --once > "$WORK/once.log" 2>&1 &
pid=$!
wait_for 5 '[[ -n "$(find "$BACKUP_DIR" -name "*.partial")" ]]'
kill -TERM "$pid"
if wait_for 3 '! kill -0 "$pid" 2> /dev/null'; then
  ok "TERM during a dump stops at once"
else
  fail "still running 3 s after TERM"
fi
wait "$pid" 2> /dev/null
[[ $? == 143 ]] && ok "--once stopped by TERM exits 143" || fail "--once exit after TERM"
[[ -z "$(find "$BACKUP_DIR" -name '*.partial')" ]] && ok "the stopped dump's partial is deleted" \
  || fail "partial left after TERM"
rm -f "$WORK/slow"
pkill -f "$FAKE/pg_dump" 2> /dev/null

# --- --due: dump on start when stale or missing ------------------------------------------------
reset
export BACKUP_TIME
BACKUP_TIME="$(date -d '-1 hour' +%H:%M)"
expect "due without dumps" 0 bash "$SCRIPT" --due
bash "$SCRIPT" --once > /dev/null
expect "not due after a dump since the last BACKUP_TIME" 1 bash "$SCRIPT" --due
touch -d '-2 hours' "$BACKUP_DIR"/*.dump
expect "due when the newest dump is older than the last BACKUP_TIME" 0 bash "$SCRIPT" --due

# --- the loop: catch-up on start, retry after a failure ----------------------------------------
reset
BACKUP_TIME="$(date -d '+2 hours' +%H:%M)"
touch -d '-27 hours' "$BACKUP_DIR/tracker-20000101-000000.dump" "$BACKUP_DIR/metabase-20000101-000000.dump"
bash "$SCRIPT" > "$WORK/loop.log" 2>&1 &
pid=$!
if wait_for 10 '(( $(dumps) >= 4 ))'; then ok "the loop dumps at once when the last round is stale"; else
  fail "no catch-up dump"; cat "$WORK/loop.log"; fi
stop_loop "$pid"
expect "healthy after the catch-up" 0 bash "$SCRIPT" --check

reset
BACKUP_TIME="$(date -d '+2 hours' +%H:%M)"
echo once > "$WORK/fail"
BACKUP_RETRY_SECONDS=1 BACKUP_MIN_SLEEP_SECONDS=1 bash "$SCRIPT" > "$WORK/loop.log" 2>&1 &
pid=$!
if wait_for 10 '(( $(dumps) >= 2 ))'; then ok "a failed dump is retried after BACKUP_RETRY_SECONDS"; else
  fail "no retry"; cat "$WORK/loop.log"; fi
stop_loop "$pid"
grep -q "retrying only those in 1 s" "$WORK/loop.log" && ok "the retry is logged" \
  || fail "retry not logged"

# FIX-D: while one database keeps failing, only it is retried (the other is not dumped again)
reset
BACKUP_TIME="$(date -d '+2 hours' +%H:%M)"
touch "$WORK/fail-metabase"
BACKUP_RETRY_SECONDS=1 BACKUP_MIN_SLEEP_SECONDS=1 bash "$SCRIPT" > "$WORK/loop.log" 2>&1 &
pid=$!
wait_for 10 '(( $(calls metabase) >= 3 ))'
[[ "$(calls tracker)" == 1 && "$(dumps tracker)" == 1 ]] \
  && ok "only the failed database is retried" \
  || fail "tracker dumped $(calls tracker) times while metabase failed"
rm -f "$WORK/fail-metabase"
if wait_for 5 '(( $(dumps metabase) >= 1 ))'; then ok "the failed database is retried until it succeeds"
else fail "metabase never retried"; cat "$WORK/loop.log"; fi
sleep 1.5
[[ "$(calls tracker)" == 1 && "$(dumps)" == 2 ]] && ok "no retry once both succeeded" \
  || fail "dumped again after success ($(calls tracker) tracker calls, $(dumps) dumps)"
stop_loop "$pid"

reset
BACKUP_TIME="$(date -d '-1 hour' +%H:%M)"
bash "$SCRIPT" --once > /dev/null
calls_before="$(wc -l < "$WORK/calls")"
bash "$SCRIPT" > "$WORK/loop.log" 2>&1 &
pid=$!
sleep 2
stop_loop "$pid"
[[ "$(wc -l < "$WORK/calls")" == "$calls_before" ]] && ok "no dump on start when the round is done" \
  || fail "dumped on start although the round was done"
grep -q "next run" "$WORK/loop.log" && ok "the loop waits for the next BACKUP_TIME" || fail "no next run"

# --- daylight saving time (FIX-D) --------------------------------------------------------------
# A fake date: "now" (date +%s) is $FAKE_NOW, and "today/tomorrow/yesterday <time>" are days
# relative to it; everything else goes to the real date. Europe/Prague skips 02:00-02:59 on
# 2027-03-28 and repeats it on 2027-10-31.
DST="$WORK/dst"
mkdir -p "$DST"
cat > "$DST/date" <<'EOF'
#!/bin/bash
today="${FAKE_NOW%% *}"
noon="$(/bin/date -d "$today 12:00" +%s)"
args=()
for a in "$@"; do
  case "$a" in
    "today "*) a="$today ${a#today }" ;;
    "tomorrow "*) a="$(/bin/date -d "@$((noon + 86400))" +%F) ${a#tomorrow }" ;;
    "yesterday "*) a="$(/bin/date -d "@$((noon - 86400))" +%F) ${a#yesterday }" ;;
  esac
  args+=("$a")
done
if [[ "${args[*]}" == "+%s" ]]; then
  exec /bin/date -d "$FAKE_NOW" +%s
fi
exec /bin/date "${args[@]}"
EOF
chmod +x "$DST/date"
dst() { # dst <now> <BACKUP_TIME> <command...>
  local now="$1" time="$2"
  shift 2
  FAKE_NOW="$now" BACKUP_TIME="$time" TZ=Europe/Prague PATH="$DST:$PATH" "$@"
}

next="$(dst "2027-03-27 03:00" 02:30 bash "$SCRIPT" --next)"
[[ "$next" == "2027-03-28 03:30 CEST" ]] && ok "02:30 skipped by the clock change runs at 03:30" \
  || fail "next run after 2027-03-27 03:00 at 02:30: '$next'"
next="$(dst "2027-03-28 01:00" 02:30 bash "$SCRIPT" --next)"
[[ "$next" == "2027-03-28 03:30 CEST" ]] && ok "also on the day itself" \
  || fail "next run after 2027-03-28 01:00 at 02:30: '$next'"
next="$(dst "2027-03-28 04:00" 02:30 bash "$SCRIPT" --next)"
[[ "$next" == "2027-03-29 02:30 CEST" ]] && ok "the day after at 02:30 again" \
  || fail "next run after 2027-03-28 04:00 at 02:30: '$next'"
next="$(dst "2027-10-30 03:00" 02:30 bash "$SCRIPT" --next)"
[[ "$next" == "2027-10-31 02:30 "* ]] && ok "the repeated 02:30 runs once" \
  || fail "next run after 2027-10-30 03:00 at 02:30: '$next'"
next="$(dst "2027-03-27 03:00" 03:00 bash "$SCRIPT" --next)"
[[ "$next" == "2027-03-28 03:00 CEST" ]] && ok "03:00 is not affected" \
  || fail "next run after 2027-03-27 03:00 at 03:00: '$next'"
# the default since the daily crawl schedule: 07:30, once on both clock-change days
next="$(dst "2027-03-27 08:00" 07:30 bash "$SCRIPT" --next)"
[[ "$next" == "2027-03-28 07:30 CEST" ]] && ok "07:30 runs once on the spring change day" \
  || fail "next run after 2027-03-27 08:00 at 07:30: '$next'"
next="$(dst "2027-10-30 08:00" 07:30 bash "$SCRIPT" --next)"
[[ "$next" == "2027-10-31 07:30 CET" ]] && ok "07:30 runs once on the autumn change day" \
  || fail "next run after 2027-10-30 08:00 at 07:30: '$next'"
next="$(dst "2027-10-31 07:31" 07:30 bash "$SCRIPT" --next)"
[[ "$next" == "2027-11-01 07:30 CET" ]] && ok "and the day after at 07:30 again" \
  || fail "next run after 2027-10-31 07:31 at 07:30: '$next'"
reset
expect "the last 02:30 before the gap is found" 0 \
  dst "2027-03-28 03:10" 02:30 bash "$SCRIPT" --due

# the re-review's case: the loop around the spring change dumped without end and filled the disk
reset
dst "2027-03-27 03:00" 02:30 bash "$SCRIPT" > "$WORK/loop.log" 2>&1 &
pid=$!
sleep 3
stop_loop "$pid"
[[ "$(dumps)" == 2 && "$(grep -c "next run" "$WORK/loop.log")" == 1 ]] \
  && ok "one round, then the loop waits for 2027-03-28 03:30" \
  || { fail "loop around the clock change: $(dumps) dumps"; cat "$WORK/loop.log"; }
grep -q "next run 2027-03-28 03:30 CEST" "$WORK/loop.log" && ok "the next run is logged" \
  || fail "wrong next run"

# a wake-up before BACKUP_TIME (a clock step) never dumps again, and every wait is at least
# BACKUP_MIN_SLEEP_SECONDS: the fake clock stands 1 s before 03:00
reset
TZ=Europe/Prague touch -d "2027-03-27 02:59:00" \
  "$BACKUP_DIR/tracker-x.dump" "$BACKUP_DIR/metabase-x.dump"
BACKUP_MIN_SLEEP_SECONDS=2 dst "2027-03-27 02:59:59" 03:00 bash "$SCRIPT" > "$WORK/loop.log" 2>&1 &
pid=$!
sleep 3.5
stop_loop "$pid"
[[ "$(wc -l < "$WORK/calls")" == 0 ]] && ok "no round when none is due after a wake-up" \
  || fail "dumped $(wc -l < "$WORK/calls") times without a due round"
grep -q "no round due" "$WORK/loop.log" && ok "the early wake-up is logged" \
  || { fail "no early wake-up"; cat "$WORK/loop.log"; }
[[ "$(grep -c "next run" "$WORK/loop.log")" -le 2 ]] && ok "the loop sleeps at least the minimum" \
  || fail "woke $(grep -c "next run" "$WORK/loop.log") times in 3.5 s"

# --- bad settings ------------------------------------------------------------------------------
expect "a bad BACKUP_TIME is refused" 2 env BACKUP_TIME=25:00 bash "$SCRIPT" --check
expect "a bad BACKUP_KEEP_DAYS is refused" 2 env BACKUP_KEEP_DAYS=0 bash "$SCRIPT" --check
expect "a bad BACKUP_MIN_SLEEP_SECONDS is refused" 2 \
  env BACKUP_MIN_SLEEP_SECONDS=0 bash "$SCRIPT" --check
expect "an unknown option is refused" 2 bash "$SCRIPT" --nope

echo "backup_test: $passed passed, $failed failed"
[[ $failed -eq 0 ]]
