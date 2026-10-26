#!/usr/bin/env bash
# Taps the first on-screen element whose text or content description matches $1
# (an extended regex), using a uiautomator dump. For scripting app setup on the
# development emulator.
set -euo pipefail
adb shell uiautomator dump /sdcard/ui.xml >/dev/null
bounds=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' \
  | grep -E "(text|content-desc)=\"($1)\"" | head -1 \
  | grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | grep -oE '[0-9]+' | tr '\n' ' ') || true
[[ -n "$bounds" ]] || { echo "not on screen: $1" >&2; exit 1; }
read -r x1 y1 x2 y2 <<< "$bounds"
adb shell input tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 ))
