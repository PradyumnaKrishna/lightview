# Test your change

This guide shows you how to run the checks, build the test data, and run the device tests on an emulator. You never need a real library or account.

## Run the checks

There is no CI. Run `tools/check.sh` before you hand changes over. It stops at the first failure and runs:

1. `./gradlew spotlessCheck detekt` with `check` on each JVM module (`:engine:common`, `:engine:source`, `:engine:media`, `:engine:models`, `:engine:core`), then `:engine:ml:testDebugUnitTest :engine:ml:lintDebug :engine:android:lintDebug`: Kotlin formatting, design limits, the engine's JVM tests, the database migration checks and Android lint.
2. `shellcheck -x tools/*.sh tools/*/*.sh`.
3. In `app/`: `flutter pub get`, `dart format`, `flutter analyze` and `flutter test`, after the engine's Gradle daemon stops, so the two builds are never in memory together.
4. `tools/size.sh`: the release APK, signed with a throwaway key, against `tools/size-baseline.tsv` (see [release.md](release.md#size-budget)).

After each commit, `tools/check.sh --changed` checks only what the commit (or everything since `--since <rev>`, plus anything uncommitted) can break: formatting, the tests of the engine modules and core packages touched, the migrations of a changed database, everything when a version or build setting changes, compiling the Android engine and host, the Dart tests that import a changed file or cover its screen, and shellcheck on changed scripts. It skips lint and the APK.

While you work, the narrower commands are quicker:

```
./gradlew :engine:core:test       # the core's tests on the JVM
./gradlew :engine:source:test     # one module's own: common, source, media or models
./gradlew spotlessApply           # format Kotlin
(cd app && dart format lib test)  # format Dart
(cd app && flutter test)          # app tests, on the fake engine
```

The sync simulation tests run 20 seeds each; `./gradlew :engine:core:test -Pseeds=200` runs more.

## Build the test data

- **Media fixtures.** Run `tools/fixtures/build.sh`. It fetches pinned public camera samples (`tools/fixtures/public-samples.txt`), generates edge cases with ffmpeg and ExifTool, and writes ExifTool's reading of every file to `.cache/fixtures/ground-truth.json`. `GroundTruthTest` compares the engine's extraction with it, and is skipped without it. Add `--large` for a 1.2 GB video for seek and download-budget tests. Nothing in `.cache/` is committed.
- **rclone crypt fixtures.** `tools/fixtures/crypt.sh` encrypts known files with real rclone in each filename mode into `engine/source/src/test/crypt`, which the tests read through `lightview.crypt`. Its output is committed; rerun it only to change the cases.
- **Photo search.** `tools/fixtures/build.sh` also fetches SigLIP 2's pinned `tokenizer.model` into `.cache/fixtures/models/`. `SentencePieceTest` checks the engine's tokenizer against the IDs Hugging Face's tokenizer gives, kept in `engine/core/src/test/resources/siglip2-tokens.json` (`tools/fixtures/siglip2_tokens.py` writes them), and is skipped without the file.

Every JVM module's tests find the fixtures through system properties the root build sets: `lightview.fixtures`, `lightview.crypt` and `lightview.places` (the bundled place table). A git worktree without fixtures of its own uses those of the checkout it belongs to. Test results are cached by what these files hold, not where they are, so a worktree or a second clone runs only the tests its changes reach.

To reproduce a bug a particular file triggers, add a generated case to these scripts. Never add personal files.

## Use the fakes in tests

- **`FakeDrive`** (in `engine/source/src/testFixtures`) serves enough of the Drive v3 API over a local folder for `DriveSource`, and can inject failures, ignore ranges or delay media.
- **`FakeEngine`** (`app/lib/infrastructure/engine/fake_engine.dart`) backs the Flutter tests. Swap it in with `fakeEngineOverrides(FakeEngine())`.

## Run the device tests on an emulator

The instrumented tests of `engine/ml` and `engine/android` need an arm64 emulator running Android 12 or later. Run them on an emulator, never on a personal phone.

1. Install an arm64 system image and create a virtual device. For example:

   ```
   sdkmanager "system-images;android-36;google_apis;arm64-v8a"
   avdmanager create avd -n lightview -k "system-images;android-36;google_apis;arm64-v8a"
   ```

2. Start it: `emulator -avd lightview -no-window &`.
3. Run the checks with the device tests:

   ```
   ANDROID_SERIAL=emulator-5554 tools/check.sh --device
   ```

   `--device` refuses to start without `ANDROID_SERIAL`.
