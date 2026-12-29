# AGENTS.md

Guidance for coding agents working on Light View. People should start with [README.md](README.md) and [CONTRIBUTING.md](CONTRIBUTING.md).

## What this is

An Android gallery that builds previews of a remote photo and video library on the phone, with smart features that run there too. It indexes a library kept in cloud storage (Google Drive folders today, plain or encrypted with rclone crypt) and the phone's own photos, and keeps everything it shows on the phone: the catalog, metadata, previews, faces and search. A library, once indexed, works without a connection.

## Contributions

Only **bug fixes** and **performance improvements** are accepted for now. Don't propose or implement new features, redesigns, broad refactors or wording changes unless the maintainer asks for them. Keep a fix to the bug in hand, with a test that fails without it; back a performance change with measurements.

## Rules every change keeps

1. **The user's media is never modified.** No upload, write, rename, move, delete or mkdir path in any layer. `MediaSource` has no write operations by design, files open in mode `"r"`, and the media token has read-only scope.
   - The one place the app writes is the storage service's hidden app folder (Drive's `appDataFolder`), from `engine/core/.../backup/sync/` only, with a token of its own limited to that folder. Everything written there is sealed with the library's key first.
   - The one exception for the phone's own photos: the user moves them to Android's trash, and back, only through `MediaStore.createTrashRequest`, and deletes for good only what is in that trash, through `MediaStore.createDeleteRequest`; Android's dialog asks the user each time, and Android empties its trash itself. No other media store write exists. `ReadOnlyArchitectureTest` enforces all three.
2. **No personal data.** Never ask for anyone's photos, account, `rclone.conf` or phone. Use public samples and generated fixtures (`tools/fixtures/build.sh`, `tools/fixtures/crypt.sh`), the emulator and the fake Drive in the source module's test fixtures (`FakeDrive`). Reproduce a real-world bug with a new generated fixture.
3. **Download once, rebuild locally.** What cost bandwidth and is needed again lives in the kept stores (tag dumps, master previews, and the thumbnail embedded in the original), keyed by the file rather than by catalog IDs. Schema, rule, thumbnail and model changes must re-derive from kept data with no downloads. A reader change is the one routine exception: it reads the headers of the file types it affects again. Any change that needs a re-download must be explicit and stay within the daily data limit.
4. **Never infer deletion from one listing.** Only a complete walk can mark files missing. Missing files are hidden, never deleted by inference: they leave the phone, with kept data no present file uses, only when the user deletes them or 30 days after a complete walk found them gone. Archiving is the user's choice too: 30 days after it, an archived item's preview leaves the phone, and unarchiving downloads it again. The user's choices always stay.

## Code design

- **Contracts first.** Define each component's inputs, outputs, failure cases and side effects before implementing it.
- **Validate at boundaries, trust inside.** The boundaries are cloud listing and reads (`MediaSource`), media bytes (`TagReader`), Android APIs (picker, grants, JobScheduler) and the Pigeon bridge. Classify failures there once, into typed results; inner code works on known-valid values, without scattered `runCatching` or defensive checks.
- **Outcomes, not exceptions, for expected cases:** a cancelled picker, an offline source, an unreadable file. Exceptions are for bugs.
- **Put behaviour with the owner of the invariant.** No service layers or `.call()` objects without a clear responsibility.
- **Comments say why.** Only for a cause, a workaround, a non-obvious invariant or genuinely complex logic. KDoc or dartdoc only where a public contract isn't clear from the signature. Never restate a name or narrate what the code does.
- **Flutter wording lives in `app/lib/l10n/app_en.arb`,** read through `context.l10n`. Keys are lowerCamel with the area first, with an `@description` where the meaning isn't obvious. Counts are ICU plurals, variants ICU selects, with placeholders instead of concatenation. `flutter pub get` regenerates the classes; they are not committed.
- **Android wording lives in `engine/android/src/main/res/values/strings.xml`,** for both Android modules: notifications, their channels and actions, the share subject. Read it with `getString`, and counts with the `plural` helpers in `notices/Notifications.kt`, which format the number as `%1$s`. Keys are `lv_` then snake_case with the area first, with a `<!-- comment -->` where the meaning isn't obvious; counts are `<plurals>`, arguments positional. A sentence in both files has the same English. No user-visible literals in Dart or Kotlin, except the diagnostics report, which stays English for support. A notice posted once is keyed by what it is about, never by its text.
- **Design limits.** detekt holds functions and constructors, data classes aside, to at most 7 parameters, along with class length, interface size and injected dispatchers (`config/detekt/`); the architecture tests (`*ArchitectureTest`, through Konsist) hold the layers, the facades' public members, at most 10 functions per class and at most 2 function-typed constructor parameters per class. What already breaks a limit is listed in a baseline or in the test, and those lists only shrink: a fixed finding must leave its baseline, which must not outgrow its limit in `build.gradle.kts`.
- **Test behaviour, not structure.** One focused test per rule, asserting the smallest outcome that proves it. Tests must survive valid refactors.

## Components

| Path | Role | Depends on |
|---|---|---|
| `engine/common` | Plain Kotlin on the JVM, like the next four: what every engine module uses (`Basics`, logging, JSON, bytes, files, preferences, `EngineInternal`) | nothing |
| `engine/source` | The read-only source contract (`MediaSource`), the phone's media source, rclone crypt and the Drive client | `engine/common` |
| `engine/media` | Metadata extraction (`TagReader`, `IsoBoxes`) and rules (`MediaRules`), the preview parsers and the place table | `engine/source` |
| `engine/models` | The model packs, their pinned downloads (`ModelFetcher`) and the ports the inference runtimes implement | `engine/common` |
| `engine/core` | The databases (SQLDelight) and kept stores, the scanner, the pipeline and its download budget, smart features, browsing, folders, sync and backups, settings and status, and `Engine`, which builds them from the ports of a `Platform`; Android sits behind those ports | the four modules above; nothing Android |
| `engine/ml` | Inference behind the models' ports, format-driven between ONNX Runtime (`.onnx`) and LiteRT (`.tflite`); the only native code in the engine | `engine/models` |
| `engine/android` | `LightViewEngine` (the Android platform and the app's lifecycle), Android databases, the media store, the Keystore, background work (`work/` owns JobScheduler), notifications, settings storage | `engine/core`, `engine/ml` |
| `app/android` | Hosts Flutter and the Pigeon hosts (`host/`); the application owns the engine for background work | `engine/android` |
| `app/lib` | The Flutter UI: `domain`, `infrastructure` (the Pigeon engine client, and a fake engine for tests and `--dart-define=ENGINE=fake`), `providers` (per-area notifiers that own state and commands), `presentation`, `ui` (design system), `routing` | the engine client |
| `tools/` | `check.sh`, fixtures with ExifTool ground truth, rclone crypt fixtures, a fake Drive server, the GeoNames place table | — |

The catalog (`catalog.db`) and what smart features found (`derived.db`) are rebuildable. The kept stores (`kept.db`) and the user's choices (`user.db`) are not, although a `user.db` from before the schema squash point is recreated like the others; only `kept.db` is never replaced. All live in no-backup storage, as do downloaded models (`models/`). See [docs/architecture/databases.md](docs/architecture/databases.md).

## Versions that trigger re-derivation

Bump these after changing their output; re-derivation then needs no downloads:

- `MediaRules.RULES_VERSION` when rule output changes;
- `Places.VERSION` when the place table or how photos are placed in it changes;
- `Analysis.FACES_VERSION` and `Analysis.IMAGE_VERSION` when pre-processing for faces or image vectors changes (a new model pack version re-derives by itself);
- `FaceLook.VERSION` when what a closer look at a face measures changes: the faces that may be covers are looked at again.

Two download again, within the daily limit:

- `TagReader.EXTRACTOR_VERSION` when extraction output changes, with the file types it affects listed in `TagReader.EXTRACTOR_CHANGES`: only their headers are read again;
- `Previews.DECODER_VERSION` when the preview codec can decode more: only originals that failed under an older version are downloaded again.

## Databases

Open every database through `CatalogSchema`, `KeptSchema`, `UserSchema` or `DerivedSchema`. A schema change needs a new `.sqm` migration beside the `.sq` files, numbered on from the last, then a new snapshot (`./gradlew :engine:core:generateMain<Catalog|Kept|User|Derived>DatabaseSchema`, run on its own); `:engine:core:check` verifies that migrating every snapshot gives the current schema. Migrations of `kept.db` and `user.db` keep every row a removed feature did not hold. Steps: [docs/developer/database-migrations.md](docs/developer/database-migrations.md).

## Commands

```
tools/check.sh --changed                                  # what the last commit (or --since <rev>) can break; after each commit
tools/check.sh                                            # every check that needs no device; once a series is ready
ANDROID_SERIAL=emulator-5554 tools/check.sh --device      # also the instrumented engine tests, on an emulator
./gradlew :engine:core:test                               # fast; GroundTruthTest needs the fixtures
./gradlew :engine:source:test                             # one module's own tests: common, source, media or models
./gradlew spotlessApply                                   # format Kotlin
./gradlew detektBaseline                                  # rewrite detekt's baselines, e.g. after a rename in a listed class
tools/fixtures/build.sh                                   # public samples, generated fixtures and ExifTool ground truth
tools/size.sh                                             # the release APK by component against tools/size-baseline.tsv
```

There is no CI: run `tools/check.sh --changed` after each commit and the full `tools/check.sh` once before a series is handed over, and report failures with their output. The changed run skips lint, the APK and tests of untouched packages; the full run catches what it misses.

- Flutter is expected on the `PATH`. Inside a sandboxed shell, `flutter` and `dart` may hang; run them unsandboxed.
- Run automated device tests on an emulator, never on a personal phone.

## Git

- Keep history linear: no merge commits.
- One focused commit per piece of work, like a pull request: a feature, or one problem and everything fixing it took, committed at once when it's finished and checked, not step by step. Unrelated work gets its own commit. Each commit passes `tools/check.sh --changed`; the series passes the full `tools/check.sh`. Subject: one short, lowercase, imperative line; body: a detailed account of what changed and why, part by part.
- Version bumps are their own commits (`bump version to 0.6.8+45`).
- A new native library or bundled asset states its size in its commit. A component of the release APK that grows by more than 0.5 MB fails the full check until `tools/size.sh --update` rewrites `tools/size-baseline.tsv` in the same commit, whose body says why.
- Never commit `.cache/`, build output, `local.properties`, keys or generated localisation files.
- No AI attribution in commits or pull requests.

## Licence

GPL-3.0-or-later. Every source file starts with `SPDX-License-Identifier: GPL-3.0-or-later` (Spotless adds it to Kotlin).

- Check the licence of any code or model weights before adding them, and keep their notices. Only GPL-3.0-compatible code may be added.
- Model packs must carry GPL-3.0-compatible licences; the current packs are GPL-3.0, MIT and Apache-2.0. Their notices live in `models-registry.json` and are shown in the app; model files are downloaded, never bundled.
- GeoNames data is CC BY 4.0: keep its attribution on the licences page.
