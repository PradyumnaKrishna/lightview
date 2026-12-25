#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Runs the checks the project relies on and stops at the first failure.
#
#   tools/check.sh                      everything that needs no emulator, once a series is ready,
#                                       with the release APK's size budget (tools/size.sh)
#   tools/check.sh --device             also the instrumented engine tests (needs ANDROID_SERIAL)
#   tools/check.sh --changed [--since <rev>]
#                                       only what the changes since <rev> (default HEAD~1, plus
#                                       anything uncommitted) can break: no lint and no APK
#
# Flutter may hang inside a sandboxed shell; run this unsandboxed.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
export PATH="$PATH:$HOME/development/flutter/bin"
# --stop reaches every daemon in a registry; this checkout's own keeps it from stopping other
# checkouts' builds. A registry the caller sets still wins.
export GRADLE_OPTS="-Dorg.gradle.daemon.registry.base=$root/.gradle/daemon-registry ${GRADLE_OPTS:-}"

mode=all
since=HEAD~1
while (($#)); do
  case "$1" in
    --device) mode=device ;;
    --changed) mode=changed ;;
    --since) since="$2"; shift ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

step() { printf '\n== %s\n' "$*"; }

# The engine's plain JVM modules, each checked with its own tests.
module_checks=(:engine:core:check :engine:common:check :engine:source:check :engine:media:check :engine:models:check)

# A second Gradle build (app/android, for the APK and the host) must not sit beside the engine's.
# They can't share a daemon: Flutter runs Gradle on Android Studio's JDK, not the one on the PATH, and
# two builds' plugins fill one daemon's code cache within a few commits, which turns its JIT off.
stop_daemons() { ./gradlew -q --stop >/dev/null 2>&1 || true; }

if [[ $mode != changed ]]; then
  trap stop_daemons EXIT

  step "Kotlin: format, design limits, engine tests, migrations, lint"
  nice -n 10 ./gradlew -q spotlessCheck detekt "${module_checks[@]}" :engine:ml:testDebugUnitTest \
    :engine:ml:lintDebug :engine:android:lintDebug

  if [[ $mode == device ]]; then
    : "${ANDROID_SERIAL:?set ANDROID_SERIAL to the emulator, never a personal device}"
    step "Instrumented engine tests on $ANDROID_SERIAL"
    ./gradlew -q :engine:ml:connectedDebugAndroidTest :engine:android:connectedDebugAndroidTest
  fi

  step "Shell scripts"
  shellcheck -x tools/*.sh tools/*/*.sh

  step "Flutter: format, analysis, tests"
  stop_daemons
  (
    cd app
    flutter pub get  # also generates lib/l10n's AppLocalizations from the ARB
    dart format --output=none --set-exit-if-changed lib test
    flutter analyze
    nice -n 10 flutter test --concurrency=2
  )

  step "Release APK: shrunk build, signed with a throwaway key, and its size budget"
  tools/size.sh

  step "All checks passed"
  exit 0
fi

# --changed: committed since $since, staged, unstaged and untracked.
changed=()
while IFS= read -r file; do
  [[ -e $file ]] && changed+=("$file")
done < <({ git diff --name-only "$since"; git ls-files --others --exclude-standard; } | sort -u)
if ((${#changed[@]} == 0)); then
  echo "Nothing changed since $since."
  exit 0
fi
printf 'Checking %d changed files since %s.\n' "${#changed[@]}" "$since"

core=engine/core/src
pkg_root=kotlin/in/onpy/lightview/engine
tasks=()
packages=()
kotlin=false core_main=false all_core_tests=false architecture=false host=false device_tests=false pigeons=false
dart=()
dart_tests=()
shells=()
for file in "${changed[@]}"; do
  case "$file" in
    *.kt | *.kts) kotlin=true ;;
  esac
  case "$file" in
    # Versions and build settings reach every module.
    gradle/* | gradle.properties | settings.gradle.kts | build.gradle.kts | engine/*/build.gradle.kts | \
      app/android/gradle/* | app/android/gradle.properties | app/android/*.gradle.kts)
      all_core_tests=true
      host=true
      tasks+=("${module_checks[@]}" :engine:ml:testDebugUnitTest :engine:android:compileDebugKotlin)
      device_tests=true
      ;;
    "$core"/main/* | "$core"/test/* | "$core"/testFixtures/*)
      [[ $file == "$core"/main/* ]] && core_main=true
      [[ $file == "$core"/testFixtures/* ]] && all_core_tests=true && device_tests=true
      # engine/core/src/<set>/kotlin/in/onpy/lightview/engine/<package>/…: that package's tests.
      rest="${file#"$core"/*/"$pkg_root"/}"
      if [[ $rest != "$file" && $rest == */* ]]; then
        packages+=("${rest%%/*}")
      fi
      # The databases' tests run their queries.
      [[ $file == "$core"/main/sqldelight* ]] && packages+=(data)
      case "$file" in
        "$core"/main/sqldelight/*) tasks+=(:engine:core:verifyMainCatalogDatabaseMigration) ;;
        "$core"/main/sqldelight-kept/*) tasks+=(:engine:core:verifyMainKeptDatabaseMigration) ;;
        "$core"/main/sqldelight-user/*) tasks+=(:engine:core:verifyMainUserDatabaseMigration) ;;
        "$core"/main/sqldelight-derived/*) tasks+=(:engine:core:verifyMainDerivedDatabaseMigration) ;;
      esac
      ;;
    engine/core/*) all_core_tests=true ;;
    # The crypt cases the core's tests read.
    engine/source/src/test/crypt/*) all_core_tests=true ;;
    engine/common/* | engine/source/* | engine/media/* | engine/models/*)
      module="${file#engine/}"
      module="${module%%/*}"
      tasks+=(":engine:$module:test")
      # The core, the ML and Android engines and the host compile against it, as against the core's own.
      core_main=true
      architecture=true
      [[ $file == engine/"$module"/src/testFixtures/* ]] && all_core_tests=true
      # The core's tests of the same package still cover it: a media/tags change runs GroundTruthTest.
      rest="${file#engine/"$module"/src/*/"$pkg_root"/}"
      if [[ $rest != "$file" && $rest == */* ]]; then
        packages+=("${rest%%/*}")
      fi
      ;;
    # The architecture tests also hold the ML and Android engines' and the host's classes, and the
    # Android engine's public surface.
    engine/ml/*) tasks+=(:engine:ml:testDebugUnitTest); architecture=true device_tests=true ;;
    engine/android/*) tasks+=(:engine:android:compileDebugKotlin); architecture=true device_tests=true ;;
    config/detekt/*) tasks+=(detekt) ;;
    app/pigeons/*) host=true pigeons=true ;;
    app/android/*) host=true; architecture=true ;;
    app/lib/*.dart | app/test/*.dart) dart+=("${file#app/}") ;;
    app/lib/l10n/*.arb | app/pubspec.*) dart+=(lib/main.dart) ;;
    tools/*.sh) shells+=("$file") ;;
  esac
done

if $core_main; then
  # Other packages, the Android engine and the host compile against the core.
  tasks+=(:engine:core:compileTestKotlin :engine:ml:compileDebugKotlin :engine:android:compileDebugKotlin)
  host=true
  device_tests=true
fi
if $device_tests; then
  # The instrumented tests run only with --device, so a changed run at least compiles them.
  tasks+=(:engine:ml:compileDebugAndroidTestKotlin :engine:android:compileDebugAndroidTestKotlin)
fi
if $all_core_tests; then
  tasks+=(:engine:core:test)
elif ((${#packages[@]})) || $architecture; then
  # The architecture tests are cheap and guard the read-only rule.
  tests=(--tests 'in.onpy.lightview.engine.*ArchitectureTest')
  for p in $(printf '%s\n' ${packages[@]+"${packages[@]}"} | sort -u); do
    tests+=(--tests "in.onpy.lightview.engine.$p.*")
  done
  tasks+=(:engine:core:test "${tests[@]}")
fi

if $kotlin; then tasks+=(detekt); fi
if $kotlin || ((${#tasks[@]})); then
  step "Kotlin: format, design limits, compile and the tests of what changed"
  # bash 3.2, macOS's own, calls an empty array unbound.
  nice -n 10 ./gradlew -q spotlessCheck ${tasks[@]+"${tasks[@]}"}
fi

if $host; then
  step "Android host: compile (no APK)"
  stop_daemons
  (
    cd app
    # What Flutter's Gradle plugin reads, which a new clone or worktree doesn't have yet.
    flutter pub get >/dev/null
    [[ -e android/local.properties ]] || flutter build apk --debug --config-only >/dev/null
  )
  # The root's wrapper, as Flutter makes the host's own. The Dart app isn't compiled with the Kotlin: the
  # Flutter step checks what changed there.
  nice -n 10 ./gradlew -q -p app/android :app:compileDebugKotlin -x :app:compileFlutterBuildDebug
  stop_daemons
fi

if ((${#shells[@]})); then
  step "Shell scripts"
  shellcheck -x "${shells[@]}"
fi

# Kotlin alone can't break Dart: the two meet in Pigeon's contracts and the files made from them.
if ((${#dart[@]})) || $pigeons; then
  step "Flutter: format, analysis, the tests of what changed"
  (
    cd app
    flutter pub get >/dev/null
    formatted=()
    for f in ${dart[@]+"${dart[@]}"}; do
      [[ $f == *.dart && $f != lib/l10n/* ]] && formatted+=("$f")
    done
    ((${#formatted[@]})) && dart format --output=none --set-exit-if-changed "${formatted[@]}"
    flutter analyze
    # A changed test, and every test that imports a changed file or covers its screen.
    for f in ${dart[@]+"${dart[@]}"}; do
      case "$f" in
        test/*_test.dart) dart_tests+=("$f") ;;
        lib/*)
          while IFS= read -r t; do dart_tests+=("$t"); done \
            < <(grep -l "package:light_view/${f#lib/}'" test/*_test.dart || true)
          if [[ $f == lib/presentation/*/* ]]; then
            area="${f#lib/presentation/}"
            area="${area%%/*}"
            [[ -e test/${area}_test.dart ]] && dart_tests+=("test/${area}_test.dart")
          fi
          ;;
      esac
    done
    if ((${#dart_tests[@]})); then
      unique=()
      while IFS= read -r t; do unique+=("$t"); done < <(printf '%s\n' "${dart_tests[@]}" | sort -u)
      nice -n 10 flutter test --concurrency=2 "${unique[@]}"
    else
      echo "No Dart test covers these files directly; the full check runs them all."
    fi
  )
fi

step "Changed checks passed (the full tools/check.sh runs once the series is ready)"
