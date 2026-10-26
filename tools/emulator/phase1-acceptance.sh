#!/usr/bin/env bash
# Acceptance test for indexing on the emulator or a USB/wireless-adb device: the real
# app, real RSAF, and the mock encrypted cloud. Verifies first index, read-only grant, add, rename, outage
# safety, missing/back, and the daily schedule.
#
# Preconditions:
#   - emulator booted with RSAF configured from rsaf-emulator.conf, or a device
#     with RSAF configured from rsaf-device.conf (WebDAV at 127.0.0.1, reached
#     through `adb reverse`, which this script sets up)
#   - with several devices attached, select one with ANDROID_SERIAL
#   - tools/fixtures/build.sh and tools/mockcloud/mockcloud.sh load have run
#   - no mock cloud server running; this script starts and stops its own
#   - app built: (cd app && flutter build apk --debug)
#
# Usage: tools/emulator/phase1-acceptance.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
APK="$ROOT/app/build/app/outputs/flutter-apk/app-debug.apk"
PKG="in.onpy.lightview"
EXPECTED_MEDIA=57
SERVER_PID=""

R() { rclone --config "$ROOT/.cache/mockcloud/rclone.conf" "$@"; }
tap() { "$ROOT/tools/emulator/tap.sh" "$1"; }
log() { printf '\n== %s\n' "$*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }

# Taps an element, retrying while the screen settles.
tap_wait() {
  local attempts="${2:-15}"
  for _ in $(seq "$attempts"); do
    tap "$1" 2>/dev/null && return 0
    sleep 1
  done
  return 1
}

# Runs SQL against a copy of the app's catalog (debug builds allow run-as).
db() {
  local dir; dir="$(mktemp -d)"
  for f in catalog.db catalog.db-wal catalog.db-shm; do
    adb exec-out run-as "$PKG" cat "no_backup/$f" > "$dir/$f" 2>/dev/null || rm -f "$dir/$f"
  done
  sqlite3 "$dir/catalog.db" "$1"
  rm -rf "$dir"
}

expect() {
  [[ "$2" == "$3" ]] || fail "$1: expected '$3', got '$2'"
  echo "ok  $1 = $2"
}

start_server() {
  "$ROOT/tools/mockcloud/mockcloud.sh" serve >/dev/null 2>&1 &
  SERVER_PID=$!
  sleep 3
}

stop_server() {
  [[ -n "$SERVER_PID" ]] && kill "$SERVER_PID" 2>/dev/null && wait "$SERVER_PID" 2>/dev/null || true
  SERVER_PID=""
}

# Undoes this script's edits to the mock cloud so reruns start from the fixtures.
restore_cloud() {
  R moveto mock-writer:Photos/generated/2024/sunset-renamed.jpg \
    mock-writer:Photos/generated/2024/rated-described.jpg 2>/dev/null || true
  R deletefile mock-writer:Photos/generated/added/new-photo.jpg 2>/dev/null || true
  R purge mock-writer:Holding 2>/dev/null || true
}

cleanup() {
  stop_server
  restore_cloud
}
trap cleanup EXIT

# Starts an index pass and waits until a newer scan run has finished.
index_and_wait() {
  local before after status
  before="$(db 'SELECT coalesce(max(id), 0) FROM scan_run;')"
  tap_wait "Index now" || fail "Index now button not available"
  for _ in $(seq 60); do
    sleep 2
    after="$(db 'SELECT coalesce(max(id), 0) FROM scan_run;')"
    status="$(db "SELECT status FROM scan_run WHERE id = $after;")"
    [[ "$after" -gt "$before" && "$status" != "running" ]] && return 0
  done
  fail "index pass did not finish"
}

# RSAF caches directory listings for 5 seconds; wait that out after editing the
# cloud so the next scan sees the change. Daily runs are unaffected.
settle() { sleep 6; }

asset_of() { db "SELECT a.id FROM asset a JOIN source_object o ON o.id = a.source_object_id WHERE o.name = '$1';"; }
last_run() { db "SELECT $1 FROM scan_run ORDER BY id DESC LIMIT 1;"; }
missing_now() { db 'SELECT count(*) FROM source_object WHERE missing_since IS NOT NULL;'; }

log "Preparing"
[[ -f "$APK" ]] || fail "build the app first: (cd app && flutter build apk --debug)"
restore_cloud
start_server
# Devices reach the host's loopback server through adb; the emulator uses 10.0.2.2.
adb reverse tcp:8099 tcp:8099 >/dev/null
adb install -r "$APK" >/dev/null
adb shell pm clear "$PKG" >/dev/null
adb shell am start -n "$PKG/.MainActivity" >/dev/null
sleep 5

log "Choose the encrypted Photos folder through the system picker"
tap_wait "Choose folder" || fail "empty-library screen not shown"
sleep 2
# The picker may reopen inside the folder it last showed; otherwise go through
# the roots drawer, which needs a moment to slide in before its items exist.
if ! tap_wait "USE THIS FOLDER|Use this folder" 2 || ! tap_wait "ALLOW|Allow" 3; then
  # Phones hide the roots behind a drawer button; tablets show them permanently.
  tap_wait "Show roots" 3 && sleep 3
  tap_wait "gcrypt" || fail "RSAF root 'gcrypt' not in the picker; is RSAF configured?"
  tap_wait "Photos" || fail "Photos folder not listed; is the mock cloud served?"
  tap_wait "USE THIS FOLDER|Use this folder" || fail "picker did not reach the folder"
  tap_wait "ALLOW|Allow" || fail "picker did not ask for access"
fi

for _ in $(seq 60); do
  sleep 2
  [[ "$(last_run status 2>/dev/null)" == "complete" ]] && break
done
expect "chosen folder" "$(db 'SELECT display_name FROM library_source;')" "Photos"
expect "first index status" "$(last_run status)" "complete"
expect "files indexed" "$(last_run added)" "$EXPECTED_MEDIA"

log "Only read access is persisted"
grant="$(adb shell dumpsys activity permissions | grep -A1 "targetPkg=$PKG" | grep -oE 'persisted=0x[0-9a-f]+' | head -1)"
expect "persisted grant" "$grant" "persisted=0x1"

log "Add one photo and rename another"
renamed_before="$(asset_of rated-described.jpg)"
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=1200x900 -frames:v 1 "$ROOT/.cache/new-photo.jpg"
R copyto "$ROOT/.cache/new-photo.jpg" mock-writer:Photos/generated/added/new-photo.jpg
R moveto mock-writer:Photos/generated/2024/rated-described.jpg mock-writer:Photos/generated/2024/sunset-renamed.jpg
settle
index_and_wait
expect "added" "$(last_run added)" "1"
expect "moved" "$(last_run moved)" "1"
expect "renamed photo keeps its asset" "$(asset_of sunset-renamed.jpg)" "$renamed_before"

log "Cloud offline: nothing may be marked missing"
stop_server
settle
index_and_wait
expect "offline scan status" "$(last_run status)" "incomplete"
expect "missing after outage" "$(missing_now)" "0"
start_server
settle

log "File removed, then restored"
restored_before="$(asset_of new-photo.jpg)"
R moveto mock-writer:Photos/generated/added/new-photo.jpg mock-writer:Holding/new-photo.jpg
settle
index_and_wait
expect "missing after removal" "$(missing_now)" "1"
R moveto mock-writer:Holding/new-photo.jpg mock-writer:Photos/generated/added/new-photo.jpg
settle
index_and_wait
expect "reappeared" "$(last_run reappeared)" "1"
expect "restored photo keeps its asset" "$(asset_of new-photo.jpg)" "$restored_before"

log "Daily index is scheduled with its constraints"
job="$(adb shell dumpsys jobscheduler | grep -A30 "$PKG/androidx.work" | grep -m1 'Required constraints' || true)"
[[ "$job" == *BATTERY_NOT_LOW*CONNECTIVITY* ]] || fail "daily job missing or unconstrained: $job"
echo "ok  daily job: ${job#*: }"

log "Phase 1 acceptance passed"
