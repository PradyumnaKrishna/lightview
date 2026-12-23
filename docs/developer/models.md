# Models

This page documents Light View's five model slots, their tensor contracts, the Hugging Face
`preprocessor_config.json` fields the app understands, the flat `models-registry.json` schema, and the
checklist for publishing a model release.

## Slots and contracts

`engine/models/src/main/resources/models-registry.json` names exactly five required slots. Their keys
are stable; the files, hashes, URLs, preprocessors and licences are data.

| Slot | Role | Formats | Current input | Current output |
|---|---|---|---|---|
| `face_detector` | `FaceDetector` | `.onnx` | `input`, float32 `[1, 3, 640, 640]`, NCHW | `detections`, float32 `[N, 15]` |
| `face_recognizer` | `FaceEmbedder` | `.onnx`, `.tflite` | `input`, float32 `[n, 112, 112, 3]`, NHWC | `embedding`, float32 `[n, 512]` |
| `image_encoder` | `ImageEncoder` | `.tflite`, `.onnx` | `args_0`, float32 `[1, 3, 224, 224]`, NCHW | `output_0`, float32 `[1, 768]` |
| `text_encoder` | `TextEncoder` | `.onnx` | `input_ids`, int64 `[1, 64]` | `pooler_output`, float32 `[1, 768]` |
| `tokenizer` | `Tokenizer` | SentencePiece `.model` | text | token IDs |

The tensor names and image preprocessing values are read from each slot's registry entry and
`preprocessor_config.json`, so a replacement with another size, layout or normalization needs no Kotlin
change.

### `face_detector`

A single ONNX graph (`opset 17` for the current export), with a single float32 input and a single
float32 output:

- **Input:** name `input` (from `preprocessor.input`), shape `[1, 3, 640, 640]` (NCHW for the current
  entry; `channels_last`/NHWC is also supported). Pixels are RGB, rescaled by `rescale_factor` and
  normalized as `(value - mean) / std`; padding outside the photo is `pad_value` (114 for the current
  entry). The app packs the already-scaled photo at the top-left of the canvas.
- **Output:** name `detections` (from `preprocessor.outputs`), shape `[N, 15]` (dynamic first
  dimension; an empty result is `[0, 15]`, not an error). Each row is
  `[x1, y1, x2, y2, score, lx, ly, rx, ry, nx, ny, mlx, mly, mrx, mry]` in letterboxed input
  pixels: box corners, confidence score, and five keypoints (subject's left eye, right eye, nose, left
  mouth corner, right mouth corner).
- **Post-processing:** anchor/sigmoid/objectness decoding and the low score floor are baked into the
  ONNX graph (the current export keeps rows from score 0.25). Kotlin's `Boxes15` filters finite boxes
  with `score >= 0.45f`, applies IoU non-maximum suppression at `0.40f` (at most 100 faces), un-projects
  the letterbox scale/pad back to original photo pixels, and returns boxes and keypoints as fractions of
  the upright photo plus the highest raw score seen. `Contract.Image.dimension` is `0`.

### `face_recognizer`

An `.onnx` or `.tflite` model taking a batch of aligned face chips:

- **Input:** name `input`, float32 `[n, 112, 112, 3]` for the current NHWC entry (the contract's
  `data_format` selects NCHW or NHWC), dynamic batch `n` (the app sends up to 4 chips per call). RGB
  values are normalized as `(value - mean) / std`; the current entry uses mean 127.5 and std 128 with
  `do_rescale: false`.
- **Output:** name `embedding`, float32 `[n, 512]`, raw un-normalised embeddings. Kotlin checks
  finite values, normalises each vector for cosine grouping, and keeps the raw length as a face-quality
  signal. `Contract.Image.dimension` is `512`.

### `image_encoder`

A LiteRT `.tflite` or ONNX `.onnx` image encoder, chosen by file extension at runtime:

- **Input:** name `args_0`, float32 `[1, 3, 224, 224]` for the current NCHW entry. The prepared photo
  is stretched to the contract's width and height with bilinear resampling, rescaled and normalized by
  the slot's preprocessor config (current SigLIP entry: mean 127.5 and std 127.5, from `[0.5, 0.5, 0.5]`
  with `rescale_factor` 1/255).
- **Output:** name `output_0`, float32 `[1, 768]` (single output; `Contract.Image.dimension` is `768`).
  Kotlin checks the output length and normalises the vector to unit length before storing it as int8.
  The optional `accelerator: "gpu"` lets the LiteRT image encoder open on the GPU with CPU fallback.

### `text_encoder`

An ONNX model for search queries:

- **Input:** name `input_ids`, int64 `[1, 64]` (`preprocessor.length` is 64). Token IDs come from the
  SentencePiece tokenizer; queries are lowercased by the caller, ended with EOS, and padded to the
  contract length. No attention mask input is used.
- **Output:** name `pooler_output`, float32 `[1, 768]` (`preprocessor.dimension` matches the image
  encoder's dimension). Kotlin normalises it and compares it by cosine with the active image vectors.
  The text contract is stored in the slot's `preprocessor` object as `input`, `outputs`, `length` and
  `dimension`.

### `tokenizer`

A SentencePiece `.model` file. It is read by `SentencePiece` in `engine/core`, never by a runtime, and
its contract is `Contract.Vocabulary`. The piece vocabulary must include the special pieces and byte
pieces; the tokenizer preserves case (callers lowercase query text) and truncates to the text encoder's
`length` while keeping room for EOS.

## `preprocessor_config.json`

`PreprocessorConfig` parses a Hugging Face-compatible `preprocessor_config.json` into
`Contract.Image`. A slot's registry entry carries the object inline under `preprocessor`; an optional
`preprocessor_url` records the upstream Hugging Face `preprocessor_config.json` URL when one is used.

Supported fields:

| Field | Meaning |
|---|---|
| `size` | `{"width": W, "height": H}` or `[W, H]`; a scalar side is also accepted |
| `do_rescale` | boolean; rescale pixels by `rescale_factor` |
| `rescale_factor` | number, default `1 / 255`; when `do_rescale` is true (or `rescale_factor` is present and `do_rescale` is not false), `image_mean` and `image_std` are converted from `[0, 1]` to `[0, 255]` by dividing by `rescale_factor` |
| `image_mean` | scalar or one/three element array; default `0.5` (Hugging Face's default) |
| `image_std` | scalar or one/three element array; default `0.5`; values must be finite and non-zero |
| `data_format` | `channels_first`/`nchw` (default) or `channels_last`/`nhwc` |
| `pad_value` | integer 0–255 filling the canvas outside the photo; default `0` |
| `input` | optional input tensor name; default `input` |
| `outputs` | optional array of output tensor names; default empty |
| `dimension` | optional output vector length; default `0` for detectors |
| `input`/`outputs`/`length`/`dimension` | for `text_encoder`, `outputs` holds the single output name and `length` is the token count |

Malformed configs yield `null` from `PreprocessorConfig.parse` and fail registry validation; omitted
optional fields take the defaults above.

## Flat `models-registry.json`

The bundled registry is a single flat document:

```json
{
  "version": 1,
  "models": {
    "face_detector": {
      "67d4b0f2…64 hex…": {
        "component": "people",
        "file": "face_detector.onnx",
        "bytes": 11023306,
        "session_bytes": 125829120,
        "urls": ["https://github.com/…/face_detector.onnx"],
        "licence": { "name": "GPL-3.0", "url": "…", "text": "…" },
        "preprocessor": { "size": { "width": 640, "height": 640 }, "…": "…" }
      }
    },
    "face_recognizer": { "b829887e…": { "component": "people", "…": "…" } },
    "image_encoder":   { "a30ebb7b…": { "component": "photoSearch", "…": "…" } },
    "text_encoder":    { "596e6792…": { "component": "photoSearch", "…": "…" } },
    "tokenizer":       { "61a7b147…": { "component": "photoSearch", "…": "…" } }
  }
}
```

- `version` is `1`.
- `models` must contain exactly the five slot keys above, each mapping `<sha256>` (64 hex characters)
  to its entry. The top `<sha256>` key under each slot is the active release model; each active entry
  needs `component`, `file`, `bytes`, `urls`, `licence` (`name`, `url`, `text`) and, for image and
  text encoding slots, `preprocessor`. Optional fields are `session_bytes`, `accelerator` (`"gpu"`),
  and `preprocessor_url`.
- `component` is `people` or `photoSearch`. `ModelCatalog` validates that all five roles are present and builds the packs `SmartFeatures` expects:
  People's `face_detector` + `face_recognizer`, Photo search's `image_encoder`, and Photo search's
  add-on `text_encoder` + `tokenizer`. A pack with models under different licences (People's
  GPL-3.0 and MIT) combines them for display while keeping each model's original licence in the
  registry.
- `urls` are tried in order and must be on a pinned host (`ModelCatalog.HOSTS`: GitHub and Hugging
  Face, HTTPS only). Every downloaded file is checked against the **bundled** `sha256` and `bytes`.
- When every bundled URL fails, `ModelFetcher` fetches `ModelCatalog.REGISTRY_URL` and calls
  `ModelRegistry.mirrors(json, sha256)`, which looks up `models.<slot>.<sha256>.urls` directly.
  When a newer release adds a new `<sha256>` at the top of a slot, an older `<sha256>` entry with
  `{"urls": [...]}` can remain below it so older app releases still resolve mirrors for their pinned
  hash. Remote hashes, byte sizes and file names are never trusted.
- Partial bytes stay in the staging folder across mirror attempts and are only deleted after complete
  bytes fail the bundled pin; a hash mismatch discards the file.

## Model release checklist

1. **Check the licence first.** Only GPL-3.0-compatible weights may be used. Current packs are
   GPL-3.0 (face detector), MIT (face recognizer) and Apache-2.0 (image encoder, text encoder and
   tokenizer). Record the licence name, URL and notice text in the registry. Never bundle model files
   in the repository or APK.
2. **Keep conversion/export scripts outside the `lightview` repository.** Store the reproducible
   scripts, pinned upstream inputs and conversion notes in the model project alongside the release; the
   Light View repository stays free of model binaries and build tooling.
3. **Verify the exported format.** For ONNX: check opset 17, exact input/output names, shapes, dtypes
   and no custom operators; paste the exported graph's tensor signature into the slot contract. For
   TFLite: check the flatbuffer's input/output shapes and builtin operators. Confirm the model is
   deterministic and runs on ONNX Runtime/LiteRT's CPU, and on LiteRT's GPU when `accelerator` is
   `gpu`.
4. **Run the smoke checks.** Run a blank input: a detector must return `[0, 15]`, encoders/embedders
   must return finite values of the stated dimension. Verify a detector's `[N, 15]` rows are in
   letterboxed input pixels before NMS, and verify the recognizer with dynamic batch sizes (for example
   `n = 1` and `n = 3` give the same embedding for the same chip). Compare real outputs against the
   desktop reference on public fixtures.
5. **Prepare the release assets.** Include the model file(s), verbatim upstream `LICENSE-*` files,
   `NOTICE.txt` with conversion/attribution notes, and `SHA256SUMS.txt` in standard `sha256sum` format.
   Upload them to the pinned release or host.
6. **Pin the file in `models-registry.json`.** Put the exact final `sha256` as the top key under its
   slot, with its `bytes` (from `SHA256SUMS.txt`), file name, pinned URL(s), `session_bytes`,
   optional `accelerator`, licence object and `preprocessor` config. When a new file supersedes an
   older hash, keep the older `<sha256>: {"urls": [...]}` entry below it only if mirrors of that exact
   file are still served.
7. **Check derivation and tests.** Derivation keys include each model's key (slot name plus the start
   of its SHA-256), so downloaded model changes re-analyse from kept previews with no extra downloads.
   Bump `Analysis.FACES_VERSION` or `Analysis.IMAGE_VERSION` if Kotlin pre/post-processing changed.
   Run the model, ML and core tests (`./gradlew :engine:models:test :engine:ml:test :engine:core:test`)
   and `detekt`.
