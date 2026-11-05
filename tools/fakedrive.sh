#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Serves a fake Drive over a local folder to a debug build on the emulator:
#   tools/fakedrive.sh [folder] [port]      # default: .cache/fixtures/public, port 8123
# My Drive is the folder; add any of its subfolders in the app. The emulator reaches
# the host at 10.0.2.2. Stop with Ctrl-C; `tools/fakedrive.sh --off` returns the app to
# Google's Drive. Never touches a real device: ANDROID_SERIAL must name an emulator.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP=in.onpy.lightview
: "${ANDROID_SERIAL:=emulator-5554}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) echo "ANDROID_SERIAL must be an emulator" >&2; exit 1 ;; esac
export ANDROID_SERIAL

if [[ "${1:-}" == "--off" ]]; then
  adb shell run-as "$APP" rm -f no_backup/fake-drive
  adb shell am force-stop "$APP"
  echo "The app reads Google's Drive again."
  exit 0
fi

FOLDER="$(cd "${1:-$ROOT/.cache/fixtures/public}" && pwd)"
PORT="${2:-8123}"
adb shell "run-as $APP sh -c 'mkdir -p no_backup && echo http://10.0.2.2:$PORT/drive/v3 > no_backup/fake-drive'"
adb shell am force-stop "$APP"
cd "$ROOT" && ./gradlew -q :engine:core:runFakeDrive --args="$FOLDER $PORT"
