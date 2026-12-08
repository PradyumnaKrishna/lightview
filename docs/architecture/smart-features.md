# Smart features

This page explains how Light View analyses photos on the phone: the Analysis stage, how People finds, groups and names faces, how Photo search finds photos from words, and how models are downloaded and run.

Two smart features are offered: People, and Photo search, which makes an image vector for each photo (SigLIP 2) and compares the words of a search with them. Its words are typed on the Search screen ([search.md](../ui/search.md)). The code lives in `engine/core/.../ml/` (People in `ml/people/`), with inference in `engine/ml`.

## The Analysis stage

`Analysis` is a pipeline stage that **reads only kept master previews and never downloads**. A photo is analysed once its master is on the phone, and everything analysis produces can be rebuilt from kept masters.

`ModelCatalog.RELEASE` holds one `Plan` per component and mode, each an ordered list of passes:

| Pass (`PassId`) | Rank | Runs on | Models |
|---|---|---|---|
| `faces` | 10 | every photo | SCRFD 500M detector, MobileFaceNet embedder |
| `image` | 15 | every photo (Photo search) | SigLIP 2 B/16-224 image tower |
| `faces.refine` | 20 | photos where the first pass found a face or came close (`REFINE_GATE`) | a larger SCRFD, MobileFaceNet |
| `faces.compare` | 30 | faces already found (Most accurate only) | ArcFace R50 embedder |

The cheap first pass covers the library quickly; the refine pass spends a larger detector only where a face is likely. The lowest-ranked pass with photos due runs first, so a new photo gets its first pass before an old photo gets a deeper one. Within a pass, the newest photos come first.

A photo is due for a pass when its result is missing or was made under another **derivation**: the pass ID, each model's key (name plus the start of its SHA-256) and the pass version. A new model file or a version bump makes every photo due again. Faces found again (boxes overlapping by at least `Faces.SAME_FACE`) keep their IDs, so their groups survive a new model.

**Robustness.** Each attempt is counted in `WorkAttempts` before models run, so a photo that keeps killing the process is set aside. Before each photo the stage checks memory headroom against the models still to open and the thermal forecast; under strain it ends the slice and rests. Results are written to `derived.db` first, then mirrored into the catalog, so a process dying in between leaves those photos due, never claimed.

**When it runs.** By default only on the charger with a battery that is not low. Away from the app it runs only inside a job the system starts (`AnalysisJobs`), and its threads run at background priority.

## Finding and describing faces

`PassRunner` turns one decoded master into results deterministically.

1. **Detection.** SCRFD (`ScrfdDetector`) gives boxes, a score and five keypoints per face on a 640 px input.
2. **Alignment.** Keypoints are mapped back to the whole master and each face is warped onto ArcFace's five-point template (`Align` in `Faces.kt`). Cropping from the whole photo keeps detail in small faces.
3. **Embedding.** Aligned 112 px chips go to the embedder (`ArcFaceEmbedder`); vectors are normalised, and the raw length is kept as a quality signal.
4. **Quality.** `FaceQuality` keeps size, score, sharpness, pose and vector length. Tiers (Good, Fair, Poor) are computed from these against the comparer's `FaceProfile`, so bars can change without analysing again.

| | Standard | Most accurate |
|---|---|---|
| Refine detector | SCRFD 2.5G | SCRFD 10G |
| Comparer (groups with) | MobileFaceNet | ArcFace R50 |
| Offered | every phone | phones in Android's 6 GB memory tier or above |

R50 tells faces apart better but needs far more memory and time, so it is opt-in. `DerivedStore.switchComparer` makes R50 active all or nothing, once every face has its vector, so People never goes empty during the switch.

## Image vectors

The `image` pass decodes the master subsampled by a power of two (a quarter, for a 1440 px master), squeezes it to the encoder's 224 px square with plain bilinear (`Pixels.stretchedTo`), and stores the encoder's 768 values, unit length, as int8. This is the path the model's quality was measured on.

Each vector records its `ImageSet`: the encoder's model key and `Analysis.IMAGE_VERSION`. Vectors of two sets are never compared. The first set written is the one in use; a new model file or a version bump encodes every photo again into a new set, and `DerivedStore.switchImageSet` moves to it all at once when every photo has its vector or is finished for it, then drops the old set, as `switchComparer` does for faces.

## Searching by words

`LightViewEngine.photoSearch` takes the library's `SearchQuery` and gives a typed outcome: not available (Photo search off, on with its text pack still to download, downloading, or its text tower can't load, a failure to open it for this query included), or results. Results are item IDs, a snapshot the grid and viewer index into until the next search, with the number of photos still to be encoded. While Photo search isn't available, the library's own name search is the one to show.

- **Names first.** Words match names as the library's search does (file, folder, album, camera, lens, description, place), and those items come first, newest first (`Library.ranked`). Then come the items whose photo's vector scores at least `PhotoSearch.FLOOR` against the words', best first. Each item comes once; the search's filters (dates, types, camera, place, people) narrow both parts, hidden items never match, and archived ones do.
- **Words.** `PhotoSearch.scores` lowercases the words, as SigLIP 2 was trained on lowercased text and the published tokenizer keeps case. `SentencePiece` reads Gemma's `tokenizer.model` and gives the IDs Hugging Face's tokenizer gives. The text tower's pooled output, made unit length, is compared with every vector of the active set, kept in memory in step with every write (`DerivedStore.ImageVectors`). The scores of the last texts are kept until a vector changes, so the same words searched again neither encode nor score again.
- **Pairing.** Words are compared only with the active set's vectors, through the text tower of the plan that encodes with that set's model (`ModelCatalog.queryFor`). After a model swap Photo search can't load until the new model's set is complete and active.
- **The floor** (0.08) keeps 98.5% of exact COCO caption matches and about 80% of the photos a one-word query names, and lets 0.3% of unrelated photos through, at the end of the ranking.

**The text tower's memory.** It takes about 410 MB, so it opens for a search, or when the Search screen opens (`prepare`), and closes after two minutes without a search, or at once when the app goes to the background. On a phone below Android's 6 GB memory tier, or without the headroom for it, it never runs beside the image encoder (`Towers`): it holds the image pass back, asks the Analysis stage to close the encoder it keeps idle, and opens once the encoder is closed; the image pass rests until the text tower closes. On larger phones both may be open, each within the memory checks of its own.

## Grouping faces

`People.refresh` regroups from stored faces whenever faces or the user's choices change.

**Neighbour lists.** Each face keeps its `FaceGraph.K` nearest faces with their cosines (`face_near`), updated incrementally, so grouping never compares every face with every other. Vectors are stored as int8 with a scale (`Int8Vector`).

**Groups.** `FaceGroups.group` is strict, because a group holding two people costs the user a split, while two groups of one person cost only a "Same person?" answer. Good faces link only to mutual near neighbours above the profile's `link` threshold; tight groups join by average linkage above `join`; Fair faces join only a clearly best group; Poor faces are never grouped. A group keeps an earlier group's ID when it holds more than half of its faces.

**Cannot-links** block every join: two faces from one photo, faces the user confirmed for different persons, and a face the user rejected for a person whose faces are in the other group.

**Determinism.** The same faces and choices always give the same groups: faces are processed in ID order and every tie breaks by ID. `PeopleGoldenTest` pins the result on a generated library; a deliberate change rewrites its golden file.

## The user's choices always win

`People` owns the invariant that **a person is what the user said, and grouping only adds to it**. Choices are stored in `user.db` through `PersonChoices`, as operations in the choice log, so they sync and are backed up like albums. A choice names a `FaceKey`, never a detector row: the photo's `Fingerprint` and a `FaceBox` in thousandths of the upright photo, so the same key means the same face on any device and under any model.

`persons()` in `Persons.kt` places faces: confirmed faces are their person's and rejected faces never are; a group holding a person's confirmed faces becomes theirs; a lone face joins a person only when most of its nearest neighbours are theirs. The result is mirrored into the catalog's `people_person` and `people_face`, which pages read. `Likeness.kt` suggests who else a person might be, comparing with the clearest faces from each year they appear in.

## Model downloads

`ModelCatalog` lists every model file Light View can fetch, each pinned by URL, size and SHA-256. `ModelFetcher` is the only code that fetches them:

- Requests and redirects go only to `ModelCatalog.HOSTS`, over HTTPS, by GET.
- `Models.install` verifies every file in a staging folder and moves the pack into place with one rename.
- When a pack needs one file from a large archive, only that entry is read with range requests.
- What arrived stays in the staging folder, so a download resumes from it by range after a break or a dead process, until the pack installs, the user cancels or removes the component, or the pack is no longer offered. A file that fails its pin is discarded.
- Downloads are started by the user, who sees the size first, so they don't count against the daily limit or follow the mobile-data switches.
- InsightFace's packs are downloaded only after the user accepts their licence on that phone.
- Photo search has two packs, its image tower and its text tower with the tokenizer, counted together in its size and fetched together. It is searchable only once both are on; a phone with only the image pack sees the text pack as missing.
- A pack replaced by a new model's is deleted.

`ModelDownloads` keeps each download the user asked for in `ModelWants`, a file in no-backup storage, until it ends or they cancel it. It runs in the engine's `dataSync` foreground service on every Android version, as AI Edge Gallery, Organic Maps and Ente run theirs. A download the network breaks off waits in the service until the phone is online again, then resumes; one that breaks off while the phone stays online ends failed, and Try again resumes it. After a reboot or a dead process, a download resumes from its bytes when the app next comes to the front, never from the background. Stopping the app from Task Manager calls no code of the app's, so the engine reads the last exit when it next opens: a stop by the user (`ApplicationExitInfo.REASON_USER_REQUESTED`) cancels the downloads it stopped. Only one download of a component is wanted at a time.

Most accurate is committed only once every pack it needs is installed and verified. A cancel and a commit (a pack's install, or the mode's) are decided under one lock: cancelling removes what the download fetched and leaves the mode as it was, unless the commit came first, when the caller learns it was done.

Removing a feature deletes its packs and its analysis (`SmartFeatures.remove`): People's faces and groups, or Photo search's vectors. The user's choices stay. Which constants to bump after changing analysis is in [re-derivation.md](../developer/re-derivation.md).

## Runtime and licences

`OnnxRuntime` runs People's models and Photo search's text tower on ONNX Runtime for Android. In a background job it uses the cores the background cpuset allows. XNNPACK is used only for ArcFace R50, on capable phones with enough memory headroom; a session XNNPACK refuses reopens on the CPU. The text tower (4-bit weights, fp16 activations) runs on the CPU.

`LiteRtRuntime` runs Photo search's image encoder on LiteRT's `CompiledModel`, on the GPU at fp16 precision. The GPU session is compiled and run once on a blank image when it opens. If either fails, or a later run fails or gives values that aren't numbers, the GPU is refused: the same file runs on LiteRT's CPU for the rest of the session, that photo again included (`LiteRtModel`). `Device` gives the GPU up for good at its third refusal, or at a native crash inside a GPU call (a marker brackets each one); both last until the OS build changes, as GPU drivers come with OS updates. Like r50, the encoder is held until `Device` has read what the last process died with, and after two memory exits in a row with it open. The GPU needs the vendor OpenCL libraries, which LiteRT's own manifest declares as optional.

| Model or library | Source | Licence |
|---|---|---|
| SCRFD, MobileFaceNet, ArcFace R50 | InsightFace's GitHub release | non-commercial research only; accepted by the user on each phone, never bundled or re-hosted |
| SigLIP 2 B/16-224 image tower | Hugging Face, converted to LiteRT by litert-community | Apache 2.0 |
| SigLIP 2 B/16-224 text tower | Hugging Face, converted to ONNX by onnx-community | Apache 2.0 |
| Gemma tokenizer (`tokenizer.model`) | Hugging Face, Google's SigLIP 2 release | Apache 2.0 |
| ONNX Runtime | Maven Central | MIT |
| LiteRT | Google Maven | Apache 2.0 |
