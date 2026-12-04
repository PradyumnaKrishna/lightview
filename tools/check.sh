#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Runs every check the project relies on, in order, and stops at the first failure.
#
#   tools/check.sh           everything that needs no emulator
#   tools/check.sh --device  also the instrumented engine tests (needs ANDROID_SERIAL)
#
# Flutter may hang inside a sandboxed shell; run this unsandboxed.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
export PATH="$HOME/development/flutter/bin:$PATH"

device=false
[[ "${1:-}" == "--device" ]] && device=true

step() { printf '\n== %s\n' "$*"; }

step "Kotlin: format, engine tests, migrations, lint"
./gradlew -q spotlessCheck :engine:core:check :engine:ml:lintDebug :engine:android:lintDebug

if $device; then
  : "${ANDROID_SERIAL:?set ANDROID_SERIAL to the emulator, never a personal device}"
  step "Instrumented engine tests on $ANDROID_SERIAL"
  ./gradlew -q :engine:ml:connectedDebugAndroidTest :engine:android:connectedDebugAndroidTest
fi

step "Shell scripts"
shellcheck -x tools/*/*.sh

step "Flutter: format, analysis, tests, debug build"
(
  cd app
  flutter pub get  # also generates lib/l10n's AppLocalizations from the ARB
  dart format --output=none --set-exit-if-changed lib test
  flutter analyze
  flutter test
  flutter build apk --debug
)

step "All checks passed"
