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
LIGHTVIEW_KEY_PROPERTIES=~/keys/lightview/key.properties flutter build apk --release
```

The APK is `app/build/app/outputs/flutter-apk/app-release.apk`.

To try a release build without the release key, sign it with a throwaway one made outside the repository. That APK can't update an installed release, and must never be given to anyone:

```
dir="$(mktemp -d)"
keytool -genkeypair -noprompt -keystore "$dir/throwaway.jks" -storepass throwaway -keypass throwaway \
  -alias throwaway -keyalg RSA -keysize 2048 -validity 1 -dname CN=throwaway
printf 'storeFile=%s\nstorePassword=throwaway\nkeyAlias=throwaway\nkeyPassword=throwaway\n' \
  "$dir/throwaway.jks" >"$dir/key.properties"
(cd app && LIGHTVIEW_KEY_PROPERTIES="$dir/key.properties" flutter build apk --release)
```

## Shrinking

Release builds always run R8 and shrink resources; Flutter's Gradle plugin turns both on, with its own keep rules. Code that native libraries or reflection reach by name is kept by the engine modules' `consumer-rules.pro`: ONNX Runtime's and LiteRT's Java classes, the WorkManager workers whose class names are stored with queued work, and metadata-extractor's directories. Pigeon's bridge and SQLDelight's generated code use no reflection and need no rules. A new library that loads classes by name needs its rule there.

R8 writes the mapping that turns an obfuscated stack trace back into names to `app/build/app/outputs/mapping/release/mapping.txt`. Keep it with each release.

## Logs

Release builds log no token, file name, path or person's name. Engine lines go through `EngineLog`, which drops absolute paths and logs a failure by its classes and frames only, never its message; Dart's uncaught errors log their type and stack only. On a debug-capable device, `adb shell setprop log.tag.LightView DEBUG` adds the debug lines and whole stack traces to logcat.
