# Re-derive after changing output

This guide shows you which version constant to bump when your change alters what the engine derives, so phones rebuild the affected rows from kept data with no downloads.

The catalog records which version produced each derived row (`Derivations`), and each stage selects rows made under an older version as due. If you change output without a bump, existing phones keep the old results.

## Pick the constant

| You changed | Bump | Rebuilds, from |
|---|---|---|
| what `TagReader` extracts | `TagReader.EXTRACTOR_VERSION` | tag dumps, from kept header blocks |
| how `MediaRules` reads tags into dates, sizes or places | `MediaRules.RULES_VERSION` | metadata, from kept tag dumps |
| how thumbnails are made | `Previews.THUMB_VERSION` | thumbnails, from masters and kept embedded previews |
| face pre-processing (decoding, cropping, alignment, what is kept), or `FaceGraph.K` | `Analysis.FACES_VERSION` | faces, from kept masters |
| image-vector pre-processing | `Analysis.IMAGE_VERSION` | image vectors, from kept masters, into a new set that replaces the old once complete |

A new model file changes its key and re-derives every pass that uses it by itself. A change to a `FaceProfile` or `FaceQuality` bar needs no bump: it applies at the next regroup.

## Exceptions that download

- **`Previews.DECODER_VERSION`.** Bump it when the preview codec can decode more. Only originals that failed under an older version are downloaded again, within the daily data limit.
- **`Previews.MASTER_VERSION`** and **`ModelPack.version`** mean downloading again: every master, or the pack's files. Don't bump them as part of a fix unless the maintainer agrees.

## Check it

Run `./gradlew :engine:core:test`. `MetadataProcessorTest`, `PreviewProcessorTest` and `AnalysisTest` cover re-derivation without downloads.
