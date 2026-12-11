#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Reports the release APK by component against tools/size-baseline.tsv and fails when a component
# grew by more than 0.5 MB. A larger APK lands with the baseline updated in the same commit.
#
#   tools/size.sh [apk]             compare; builds the release APK first when none is given
#   tools/size.sh --update [apk]    also write the baseline from it
#
# The build is signed with a throwaway key made in a temporary directory (signing doesn't change the
# components' sizes), and the APK is deleted after, so it can't be mistaken for a real release.
# Run it unsandboxed: it runs Flutter.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
baseline="$root/tools/size-baseline.tsv"
limit=500000

update=false
if [[ ${1:-} == --update ]]; then
  update=true
  shift
fi
apk="${1:-}"

if [[ -z $apk ]]; then
  export PATH="$PATH:$HOME/development/flutter/bin"
  export GRADLE_OPTS="-Dorg.gradle.daemon.registry.base=$root/.gradle/daemon-registry ${GRADLE_OPTS:-}"
  work="$(mktemp -d)"
  trap 'rm -rf "$work"' EXIT
  keytool -genkeypair -noprompt -keystore "$work/throwaway.jks" -storepass throwaway -keypass throwaway \
    -alias throwaway -keyalg RSA -keysize 2048 -validity 1 -dname CN=throwaway >/dev/null 2>&1
  printf 'storeFile=%s\nstorePassword=throwaway\nkeyAlias=throwaway\nkeyPassword=throwaway\n' \
    "$work/throwaway.jks" >"$work/key.properties"
  (cd "$root/app" && LIGHTVIEW_KEY_PROPERTIES="$work/key.properties" nice -n 10 flutter build apk --release \
    --obfuscate --split-debug-info="$work/symbols")
  outputs="$root/app/build/app/outputs"
  mv "$outputs/flutter-apk/app-release.apk" "$work/app-release.apk"
  rm -f "$outputs/flutter-apk/app-release.apk.sha1" "$outputs/apk/release/app-release.apk"
  apk="$work/app-release.apk"
fi

# Bytes each component takes in the APK: each native library, the dex files, each asset or asset
# folder (Flutter's is one), the resources, and everything else.
current="$(
  unzip -lv "$apk" | awk '
    $1 ~ /^[0-9]+$/ && NF >= 8 {
      name = $8
      if (name ~ /^lib\/[^\/]+\/[^\/]+\.so$/) { sub(/^lib\/[^\/]+\//, "", name) }
      else if (name ~ /^classes[0-9]*\.dex$/) { name = "dex" }
      else if (name ~ /^assets\/[^\/]+\//) { split(name, part, "/"); name = "assets/" part[2] }
      else if (name ~ /^assets\//) { }
      else if (name == "resources.arsc" || name ~ /^res\//) { name = "resources" }
      else { name = "other" }
      bytes[name] += $3
    }
    END { for (n in bytes) printf "%s\t%d\n", n, bytes[n] }' | sort
)"

if $update; then
  {
    echo "# Release APK bytes by component, from tools/size.sh --update; see docs/developer/release.md."
    echo "$current"
  } >"$baseline"
fi

awk -F'\t' -v limit="$limit" -v total="$(wc -c <"$apk" | tr -d ' ')" '
  function mb(b) { return sprintf("%.2f", b / 1000000) }
  FNR == NR { if ($0 !~ /^#/) was[$1] = $2; next }
  {
    now[$1] = $2
    delta = $2 - was[$1]
    flag = delta > limit ? "  over budget" : ""
    if (flag != "") over++
    printf "%-34s %8s MB %+8.2f%s\n", $1, mb($2), delta / 1000000, flag
  }
  END {
    for (n in was) if (!(n in now)) printf "%-34s %8s MB %+8.2f (gone)\n", n, mb(0), -was[n] / 1000000
    printf "%-34s %8s MB\n", "APK", mb(total)
    if (over) {
      printf "\n%d component(s) grew by more than %s MB. If that is wanted, run tools/size.sh --update and commit the baseline with the change, saying why.\n", over, mb(limit)
      exit 1
    }
  }' "$baseline" <(echo "$current")
