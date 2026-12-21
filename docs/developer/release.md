# Build a release

This guide shows you how to sign a release build of Light View, and what the build does to it.

## Provide the release key

A release build is signed with the project's release key and fails without it. It never falls back to the debug key: Android would refuse an APK signed with another key as an update to an installed one, so a user would have to uninstall, and lose the app's data, to install it.

The key is never in the repository. Keep the keystore and its passwords outside the checkout, and point the build at them with a properties file:

```
storeFile=/absolute/path/to/release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

The build reads it from `app/android/key.properties`, which git ignores, or from the file the `LIGHTVIEW_KEY_PROPERTIES` environment variable names, which wins:

```
cd app
LIGHTVIEW_KEY_PROPERTIES=~/keys/lightview/key.properties flutter build apk --release \
  --obfuscate --split-debug-info="$HOME"/keys/lightview/symbols/0.7.0+51
```

A release build also fails without `--obfuscate --split-debug-info` (see [Dart symbols](#dart-symbols)).

The APK is `app/build/app/outputs/flutter-apk/app-release.apk`.

To try a release build without the release key, sign it with a throwaway one made outside the repository. That APK can't update an installed release, and must never be given to anyone:

```
dir="$(mktemp -d)"
keytool -genkeypair -noprompt -keystore "$dir/throwaway.jks" -storepass throwaway -keypass throwaway \
  -alias throwaway -keyalg RSA -keysize 2048 -validity 1 -dname CN=throwaway
printf 'storeFile=%s\nstorePassword=throwaway\nkeyAlias=throwaway\nkeyPassword=throwaway\n' \
  "$dir/throwaway.jks" >"$dir/key.properties"
(cd app && LIGHTVIEW_KEY_PROPERTIES="$dir/key.properties" flutter build apk --release \
  --obfuscate --split-debug-info="$dir/symbols")
```

## Shrinking

Release builds always run R8 and shrink resources; Flutter's Gradle plugin turns both on, with its own keep rules. Code that native libraries or reflection reach by name is kept by a rule in the module that needs it: ONNX Runtime's and LiteRT's Java classes by `engine/ml/consumer-rules.pro`, and the directory constructors metadata-extractor calls reflectively by `engine/media/src/main/resources/META-INF/proguard/metadata-extractor.pro`, which travels in the media module's jar. WorkManager's own rules keep the workers whose class names are stored with queued work. Pigeon's bridge and SQLDelight's generated code use no reflection and need no rules. A new library that loads classes by name needs its rule in the module that uses it.

R8 writes the mapping that turns an obfuscated stack trace back into names to `app/build/app/outputs/mapping/release/mapping.txt`. Keep it with each release.

## Dart symbols

`--split-debug-info` moves the Dart code's symbols out of `libapp.so` into `app.android-arm64.symbols` in the given folder, and `--obfuscate` renames its classes and functions, so the APK is smaller and a stack trace from it reads as addresses and short names. Keep that folder for every release, outside the repository, under the release's version, beside the R8 mapping: `~/keys/lightview/symbols/<version>/` with the key is a good place. Without it a crash in that release can't be read. Turn a stack trace back into names with:

```
flutter symbolize -i trace.txt -d ~/keys/lightview/symbols/0.7.0+51/app.android-arm64.symbols
```

## ONNX Runtime

The engine uses an ONNX Runtime built from Microsoft's source rather than the one on Maven Central, which carries every operator, NNAPI, WebGPU and four architectures: about 34 MB of native code in the APK against 14. `engine/ml/libs/onnxruntime-android.aar` is built by `tools/onnxruntime/build.sh` for arm64 with the CPU and XNNPACK providers, no telemetry, and CPU kernels only for the operators in `tools/onnxruntime/operators.config`. It is not committed, so the repository's history doesn't carry every version of it: build it once, keep a copy outside the repository, and copy it back into a new clone. F-Droid builds it from the script, which pins the version.

A model needing an operator the build left out fails to open. When the catalog gets or changes an ONNX model, put the catalog's `.onnx` files in one folder, then:

```
tools/onnxruntime/operators.sh <folder>    # rewrites operators.config
tools/onnxruntime/build.sh                 # rebuilds the AAR, about an hour
tools/onnxruntime/parity.sh <folder>       # every model opens and matches the full build, on this machine
```

Then open every pack on a phone. `build.sh` also writes `onnxruntime-android.aar.sha256` beside the AAR, with its sum and `operators.config`'s; `tools/check.sh` fails when either no longer matches, so a changed operator list can't land without a rebuilt AAR. Commit `operators.config` and the `.sha256` together, with the AAR's size in the commit. To move to a newer ONNX Runtime, change the commit in `build.sh` and the version in `operators.sh` and `parity.sh`.

## Logs

Release builds log no token, file name, path or person's name. Engine lines go through `EngineLog`, which drops absolute paths and logs a failure by its classes and frames only, never its message; Dart's uncaught errors log their type and stack only. Over adb, `adb shell setprop log.tag.LightView DEBUG` adds the debug lines and whole stack traces to logcat.

## Size budget

`tools/size.sh` builds the release APK, signed with a throwaway key, and reports it by component: each native library, the dex files, each asset or asset folder, the resources, and the rest. It compares them with `tools/size-baseline.tsv` and fails when one grew by more than 0.5 MB. The full `tools/check.sh` runs it, so the check needs no release key. It deletes the APK it built, which can't be mistaken for a real release.

When the growth is wanted, update the baseline in the same commit and say why in its body:

```
tools/size.sh --update
```

To report an APK you built yourself, pass it: `tools/size.sh app/build/app/outputs/flutter-apk/app-release.apk`.
