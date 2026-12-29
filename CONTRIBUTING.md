# Contributing to Light View

Thanks for your interest. Light View is still finding its shape, so for now it accepts two kinds of contribution:

- **Bug fixes:** something that crashes, gives a wrong result, loses data or misbehaves on a phone.
- **Performance improvements:** less time, memory, battery or data for the same result, with numbers to show it.

New features, redesigns, refactors and wording changes are not being accepted yet. That will change once the direction of the app is clearer. If you have an idea, you are welcome to open an issue to discuss it, but please don't open a pull request for it.

## Reporting a bug

Open an issue with:

- what you did, what you expected and what happened instead;
- the app version (Settings › About) and your phone model and Android version;
- if you can, the report from Library health (Share report), which names no file or folder.

Never attach your own photos, account details or `rclone.conf`. If a particular file triggers the bug, describe it (format, camera, size, what is unusual about it) and we will reproduce it with a generated fixture.

Report security issues privately, as described in [SECURITY.md](SECURITY.md).

## Pull requests

Before you start on a fix, check that an issue exists for it, or open one, so the approach can be agreed first.

A pull request should:

- fix one bug or make one improvement, with a description of the cause;
- include a test that fails without the fix, where the bug can be tested;
- for performance work, state what you measured, how, and on which device, before and after;
- pass `tools/check.sh`.

### Rules every change keeps

- **The user's media is never modified.** No code path may upload, rename, move or delete files in the user's library. The one exception: the user may move the phone's own photos to Android's trash and back, and delete them from there, each time through Android's own dialog.
- **No personal data in the repository or in tests.** Use the public samples and generated fixtures (`tools/fixtures/build.sh`, `tools/fixtures/crypt.sh`).
- **Download once, rebuild on the phone.** What cost bandwidth and is needed again is kept; schema, rule, thumbnail and model changes must re-derive from kept data with no downloads. A reader change reads again only the headers of the file types it affects.
- **Nothing is deleted on the strength of one listing.** Only a complete walk of a folder can mark files missing.

## Development setup

See [docs/developer/setup.md](docs/developer/setup.md) for the prerequisites and the build, and [docs/developer/testing.md](docs/developer/testing.md) for the test data. In short:

```
./gradlew spotlessApply      # format Kotlin
tools/check.sh --changed     # what your last commit can break: after each commit
tools/check.sh               # every check that needs no device: before handing changes over
```

Tests that compare metadata extraction with ExifTool need the fixtures: run `tools/fixtures/build.sh` once. If you change how metadata is interpreted, bump `MediaRules.RULES_VERSION` so existing catalogs re-derive with no downloads. If you change how it is extracted, bump `TagReader.EXTRACTOR_VERSION` and name the file types affected in `TagReader.EXTRACTOR_CHANGES`: only their headers are read again, within the daily data limit.

## Conventions

- **Kotlin:** ktlint official style through Spotless, 120 columns.
- **Dart:** `flutter_lints` plus the options in `app/analysis_options.yaml`, formatted at 120 columns. User-visible text lives in `app/lib/l10n/app_en.arb`.
- **Android:** notification text lives in `engine/android/src/main/res/values/strings.xml`.
- **Comments** explain why the code is the way it is: a cause, a workaround, a non-obvious invariant. Not what it plainly does.
- **Tests** protect behaviour, not implementation details: one focused test per rule.
- **Commits:** a short, lowercase, imperative subject (`stop reads at the moof box`) and a body that explains why.
- Every source file starts with `SPDX-License-Identifier: GPL-3.0-or-later`.

## Licence

By contributing, you agree that your contributions are licensed under the [GNU General Public License v3.0 or later](LICENSE).
