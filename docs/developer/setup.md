# Set up and run Light View

This guide shows you how to install the tools, build the app, and run it without a real library or account.

## Install the prerequisites

1. Install JDK 17. The engine builds with `jvmToolchain(17)`.
2. Install the Android SDK. The app targets Android 12 (API 31) and later, arm64 only.
3. Install Flutter from the stable channel with git:

   ```
   git clone -b stable https://github.com/flutter/flutter.git ~/development/flutter
   export PATH="$HOME/development/flutter/bin:$PATH"
   ```

   `tools/check.sh` and `tools/size.sh` use the Flutter on your `PATH`, and fall back to `~/development/flutter/bin`. On macOS, avoid Homebrew's Flutter: Gatekeeper can stall its Dart binary on a prompt, and `flutter` then hangs. Inside a sandboxed shell, `flutter` and `dart` may also hang; run them unsandboxed.

4. Build the ONNX Runtime library the engine links with `tools/onnxruntime/build.sh` (about an hour; it lists what it needs). It is not committed: keep the built `engine/ml/libs/onnxruntime-android.aar` and copy it into a new clone rather than building again.
5. Install the tools the fixtures and checks use: `exiftool`, `ffmpeg`, `cwebp`, `jq` and `git` for `tools/fixtures/build.sh`; `rclone` and `python3` for `tools/fixtures/crypt.sh`; `shellcheck` for `tools/check.sh`.

## Build and install

The Android build of the Flutter app includes the repository's root Gradle build, so the engine compiles with it. To build a debug APK and install it on a connected emulator:

```
cd app
flutter build apk --debug
flutter install
```

## Run the UI on a fake engine

To work on the UI with no Kotlin engine behind it, run the app on `FakeEngine`, a generated library:

```
cd app
flutter run --dart-define=ENGINE=fake
```

## Run the app against a fake Drive

To run the real engine on a debug build in the emulator, serve a local folder as My Drive:

1. Run `tools/fakedrive.sh [folder] [port]`. The defaults are `.cache/fixtures/public` and port 8123; the emulator reaches the host at `10.0.2.2`.
2. In the app, add any subfolder of the served folder.
3. To return the app to Google's Drive, run `tools/fakedrive.sh --off`.

Without `--device`, the script accepts only an `emulator-*` serial. On a phone or tablet kept for testing, pass `--device` first with its serial (`ANDROID_SERIAL=<serial> tools/fakedrive.sh --device`, and `--device --off`): it reaches the host at `127.0.0.1` through `adb reverse`, which the script removes when it stops. Release builds ignore the switch. To run the tests, see [testing.md](testing.md).

## Regenerate the Pigeon bridge

After changing a contract in `app/pigeons/`, run `dart run pigeon --input pigeons/<name>.dart` from `app/`, then `dart format lib`. The generated files are committed, and `tools/check.sh` checks their formatting.
