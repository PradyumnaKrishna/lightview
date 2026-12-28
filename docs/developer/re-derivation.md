# Re-derive after changing output

This guide shows you which version constant to bump when your change alters what the engine derives, so phones rebuild the affected rows, from kept data where they can.

The catalog records which version produced each derived row (`Derivations`), and each stage selects rows made under an older version as due. If you change output without a bump, existing phones keep the old results.

## Pick the constant

| You changed | Bump | Rebuilds, from |
|---|---|---|
| how `MediaRules` reads tags into dates, sizes or places | `MediaRules.RULES_VERSION` | metadata, from kept tag dumps |
| the place table (`tools/geonames/build.sh`) or how photos are placed in it | `Places.VERSION` | places and areas, from kept metadata |
| how thumbnails are made | `Previews.THUMB_VERSION` | thumbnails, from masters, or kept embedded previews for items without one |
| face pre-processing (decoding, cropping, alignment, what is kept), or `FaceGraph.K` | `Analysis.FACES_VERSION` | faces, from kept masters |
| what a closer look at a face measures (`FaceLook`) | `FaceLook.VERSION` | the faces that may be covers, from kept masters |
| image-vector pre-processing | `Analysis.IMAGE_VERSION` | image vectors, from kept masters, into a new set that replaces the old once complete |

A new model file changes its key and re-derives every pass that uses it by itself. A change to a `FaceProfile` or `FaceQuality` bar needs no bump: it applies at the next regroup. Lowering a Poor bar is the exception: faces under it were stored with no vector, so it needs a new `Analysis.FACES_VERSION`.

## Exceptions that download

- **`TagReader.EXTRACTOR_VERSION`.** Bump it when what `TagReader` extracts changes, and list the file types the change affects under the new version in `TagReader.EXTRACTOR_CHANGES` (metadata-extractor's `FileType`s). Only the headers of those types are read again, within the daily data limit, usually one 64 KiB block a file; other files' tag dumps stay current. A version left out of the map affects every type, and files whose dump names no type (they could not be read) are read again by every bump.
- **`Previews.DECODER_VERSION`.** Bump it when the preview codec can decode more. Only originals that failed under an older version are downloaded again, within the daily data limit.
- **`Previews.MASTER_VERSION`** and **`ModelPack.version`** mean downloading again: every master, or the pack's files. Don't bump them as part of a fix unless the maintainer agrees.

## Check it

Run `./gradlew :engine:core:test`. `MetadataProcessorTest`, `MastersTest` and `AnalysisTest` cover re-derivation, and that an extractor bump reads only the types it names.
