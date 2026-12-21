#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Serves a fake Drive over a local folder to a debug build on the emulator, or on a test device:
#   tools/fakedrive.sh [--device] [folder] [port]   # default: .cache/fixtures/public, port 8123
# My Drive is the folder; add any of its subfolders in the app. The emulator reaches the host at
# 10.0.2.2; a device given with --device reaches it at 127.0.0.1 through adb reverse. Stop with
# Ctrl-C; `tools/fakedrive.sh [--device] --off` returns the app to Google's Drive.
# Without --device, ANDROID_SERIAL must name an emulator, so a personal phone isn't touched by
# mistake; with it, ANDROID_SERIAL must name the dedicated test device.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP=in.onpy.lightview.dev
if [[ ${1:-} == --device ]]; then
  shift
  : "${ANDROID_SERIAL:?set ANDROID_SERIAL to the test device}"
  HOST=127.0.0.1
else
  : "${ANDROID_SERIAL:=emulator-5554}"
  case "$ANDROID_SERIAL" in
    emulator-*) ;;
    *) echo "ANDROID_SERIAL must be an emulator; pass --device for a test device" >&2; exit 1 ;;
  esac
  HOST=10.0.2.2
fi
export ANDROID_SERIAL

if [[ "${1:-}" == "--off" ]]; then
  adb shell run-as "$APP" rm -f no_backup/fake-drive
  adb shell am force-stop "$APP"
  echo "The app reads Google's Drive again."
  exit 0
fi

FOLDER="$(cd "${1:-$ROOT/.cache/fixtures/public}" && pwd)"
PORT="${2:-8123}"
if [[ $HOST == 127.0.0.1 ]]; then
  adb reverse "tcp:$PORT" "tcp:$PORT" >/dev/null
  trap 'adb reverse --remove "tcp:$PORT" >/dev/null 2>&1 || true' EXIT
fi
adb shell "run-as $APP sh -c 'mkdir -p no_backup && echo http://$HOST:$PORT/drive/v3 > no_backup/fake-drive'"
adb shell am force-stop "$APP"
cd "$ROOT" && ./gradlew -q :engine:source:runFakeDrive --args="$FOLDER $PORT"
