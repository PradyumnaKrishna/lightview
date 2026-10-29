#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds engine/rcbridge (Light View's read-only rclone bridge) for Android with
# gomobile, and unpacks it where engine/android's Gradle build picks it up:
#   engine/android/build/rcbridge/rcbridge.jar   Java bindings
#   engine/android/build/rcbridge/jni/<abi>/     the native library
# (A library module cannot depend on a local .aar, so the AAR is unpacked.)
#
# Needs: Go, gomobile and gobind (go install golang.org/x/mobile/cmd/{gomobile,gobind}@latest),
# and the Android NDK (ANDROID_NDK_HOME, or the newest under the SDK).
#
# Usage: tools/rcbridge/build.sh
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
out="$root/engine/android/build/rcbridge"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  ANDROID_NDK_HOME="$(find "$ANDROID_HOME/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
  export ANDROID_NDK_HOME
fi
gopath="$(go env GOPATH)"
export PATH="$gopath/bin:$PATH"

rm -rf "$out" && mkdir -p "$out"
(cd "$root/engine/rcbridge" &&
  gomobile bind -target=android/arm64 -androidapi 31 -javapkg in.onpy.lightview \
    -trimpath -ldflags="-s -w" -o "$out/rcbridge.aar" .)
unzip -q "$out/rcbridge.aar" classes.jar 'jni/*' -d "$out"
mv "$out/classes.jar" "$out/rcbridge.jar"
rm -f "$out/rcbridge.aar" "$out/rcbridge-sources.jar"
echo "rcbridge: $(du -sh "$out/jni" | cut -f1) native, $(du -h "$out/rcbridge.jar" | cut -f1) bindings → $out"
