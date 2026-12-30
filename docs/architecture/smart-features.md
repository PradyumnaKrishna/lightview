# Smart features

This page explains how Light View analyses photos on the phone: the Analysis stage, how People finds, groups and names faces, how Photo search finds photos from words, and how models are downloaded and run.

Two smart features are offered: People, and Photo search, which makes an image vector for each photo and compares the words of a search with them. Its words are typed on the Search screen ([search.md](../ui/search.md)). The code lives in `engine/core/.../smart/` (People in `smart/people/`), with the model slots, packs, contracts and preprocessing configs in `engine/models/src/main/resources/models-registry.json` and inference in `engine/ml`.

## The Analysis stage

`Analysis` is a pipeline stage that **reads only kept master previews and never downloads**. A photo is analysed once its master is on the phone, and everything analysis produces can be rebuilt from kept masters.

`AnalysisPlans.RELEASE` holds one single-pass `Plan` per component:

| Pass (`PassId`) | Rank | Runs on | Models |
|---|---|---|---|
| `faces` | 10 | every photo | the `face-detector` and `face-recognizer` slots |
| `image` | 15 | every photo (Photo search) | the `image-encoder` slot |

The lowest-ranked pass with photos due runs first. Within a pass, the newest photos come first.

A photo is due for a pass when its result is missing or was made under another **derivation**: the pass ID, each model's key (name plus the start of its SHA-256) and the pass version. A new model file or a version bump makes every photo due again. Faces found again (boxes overlapping by at least `Faces.SAME_FACE`) keep their IDs, so their groups survive a new model.

**Robustness.** Each attempt is counted in `WorkAttempts` before models run, so a photo that keeps killing the process is set aside. Before each photo the stage checks memory headroom against the models still to open and the thermal forecast; under strain it ends the slice and rests. Results are written to `derived.db` first, then mirrored into the catalog, so a process dying in between leaves those photos due, never claimed.

**When it runs.** By default only on the charger with a battery that is not low, and never under Battery Saver. It runs only inside a job the system starts (`AnalysisJobs`), whether the app is open or closed: the app's own run leaves it waiting for that job, so opening or closing the app neither starts, stops nor speeds it up. Each job runs for at most eight minutes, inside JobScheduler's ten, and queues the next with what is left. Its threads run at background priority.

## Finding and describing faces

`PassRunner` turns one decoded master into results deterministically.

1. **Detection.** The detector slot declares its input size, layout, normalization and pad in a Hugging Face `preprocessor_config.json`. `Pixels.planes` packs the photo, `OnnxFaceDetector` runs the ONNX graph, and `Boxes15` reads its single `[N, 15]` output: boxes, a score and five keypoints per face in input pixels, filtered at score 0.45 and non-maximum-suppressed at IoU 0.40.
2. **Alignment.** Keypoints are mapped back to the whole master and each face is warped onto the five-point template (`Align` in `Faces.kt`). Cropping from the whole photo keeps detail in small faces.
3. **Embedding.** Aligned chips go to the face-recognizer slot, through `OnnxFaceEmbedder` or `LiteRtFaceEmbedder` as its file format and contract require; vectors are normalised, and the raw length is kept as a quality signal.
4. **Quality.** `FaceQuality` keeps size, score, sharpness, pose and vector length. Tiers (Good, Fair, Poor) are computed from these against the default `FaceProfile`, so the Good bar can change without analysing again. Poor faces keep their box and these numbers but no vector, as they are never grouped, so lowering the Poor bar needs a new `Analysis.FACES_VERSION`.

**Covers.** `Covers` picks the face that stands for a person and Choose cover's suggestions: sharp eyes, a face turned to the camera, good light and a smile, each judged beside the person's own other faces, as a fixed bar would call darker skin badly lit. A face cut off by the photo's edge, beside someone else, badly lit, turned away or looking down comes after every other. Most of it isn't stored with a face, so while the app is open `CoverLooks` looks closer at the clearest 24 faces of each person, and 12 of each of the 40 largest groups nobody named: it finds them again in their kept preview, or the phone's own photo, and keeps what `FaceLook` measures in `derived.db`. It works in short rounds between regroups and leaves a phone that is hot or short of memory alone. Until a person's faces were looked at, `FaceQuality.cover` stands in. A cover gives way only to a clearly better one, and one the user chose never does. The choice is kept as 2 added to the face's score in the catalog's `asset_face`, so it leads its person's faces through a merge or a new name.

`DerivedStore.switchComparer` makes a new comparer active all or nothing once every face has its vector, so People never goes empty during a model switch.

## Image vectors

The `image` pass decodes the master subsampled by a power of two (a quarter, for a 1440 px master), squeezes it to the encoder contract's square with plain bilinear (`Pixels.stretchedTo`), and stores the encoder's vector, unit length, as int8. The size, layout and normalization come from the slot's `preprocessor_config.json` in `models-registry.json`.

Each vector records its `ImageSet`: the encoder's model key and `Analysis.IMAGE_VERSION`. Vectors of two sets are never compared. The first set written is the one in use; a new model file or a version bump encodes every photo again into a new set, and `ImageVectorStore.switch` moves to it all at once when every photo has its vector or is finished for it, then drops the old set, as `switchComparer` does for faces.

## Searching by words

A search goes through `Search.search` (package `search`), with Photo search on or off. Cancelled (the host cancels one a later search supersedes or the app no longer waits for), it stops before its next encode. It takes the typed words, the clauses set by hand, the readings taken back and what the owner picked among the things some words name alike. A clause is values of one kind (people, a place, dates, a camera, types, collections) held together: all of them (people set by hand together), any of them ("or"), or none ("not"). Its answer is chips (each clause read from the words, lit, guessed or undecided, with everything its words name alike when they name several), the words left, item IDs (a snapshot the grid and viewer index into until the next search), its sections, and what Photo search made of it: not asked (no words), ready with the number of photos still to be encoded, or why it didn't rank (off, its text pack still to download, downloading, its first indexing not over, or its text tower can't load).

- **Words fill clauses.** `Reader` reads the words, as English, against the library's own names (`Vocabulary`: named people with photos shown, places with photos and their other names, cameras, words for types and for favorites) and dates in words, longest first; what fills what, with examples, is in [search.md](../ui/search.md). A person's or place's whole name of five letters or more is also read with a typo and the right first letter, never from a common word (`COMMON_WORDS`); a reading filled from a common word is unsure, so its words are searched as words too. A place with no photos is looked up in the place table (`Gazetteer`, loaded only then and kept in flat arrays, about 12 MB for the bundled table) and steps up to its region or else its country when the library has photos there; a typo or a step up is a guess, and unsure. At one place in the words a person's whole name wins over a date, a date over a place, a place over a camera, a camera over a word for a type or favorites, and any of them over part of someone's name; of places, one's own name over another's other name, then a city over its district or region. Words naming several things alike make one undecided chip; what the owner picks among them replaces the reading, lit, while Search is open (the app keeps the picks in its requests).
- **Operators.** "or", "and", "not", "without" and "except" make clauses as [search.md](../ui/search.md) describes; before a word that names nothing, a negation counts that word's Photo search score against each photo. A kind set by hand isn't filled again by the words (excluding one still is), except people, who add up; of each kind but people only the first value read applies, and a second stays a word for names, never for the image model.
- **Names never reach the image model.** It reads a name as whatever the word means ("robin" as a bird) and scores a place's name as high as a real object, so only the words left, with dates and type words, go to Photo search; a person, place or camera read for sure, the connectors that only joined them and anything excluded never do.
- **One scan.** `SearchIndex.candidates` reads the photos the clauses may keep once, narrowed by every clause as far as SQL can tell (an unsure reading's by those set by hand only) and, when Photo search's scores fit, by the words to the photos they name or it scores, with the columns the clauses need (latitude, country, place, camera, a type mask, a mask of the collections) and two flags for the photos the words, and an unsure reading's words searched as words, name in the FTS4 index (`SearchDocs`, whose changed documents are written with their index in one batch before a search matches words and after the place pass). Every clause, set by hand or read from words, then becomes a set over those rows: people and places by one small indexed read each (a city's area and ring with their distances), dates, types, collections and cameras from the columns. The tiers are set work over them; browsing a search's clauses by date (no words) holds them the same way without a city's ring, keeping the last clauses' photos until the library changes, and with a place chosen the app asks `Search` first, showing its tiers when a city brings a Nearby section.
- **Tiers.** First, everything holding: name matches first, best Photo search score then newest, then the items whose photo's vector scores at least `PhotoSearch.FLOOR` (`FILTER_FLOOR` when a person or place narrows the photos) against the words', best first; with no words, newest first. For a city, the photos in its ring around it come next, in a section of their own, nearest first when there are no words. When the clauses together hold nothing, nothing is found. When a sure reading's words match none of what the clauses hold ("trip" in "trip to kerala"), the scan is read once more without the words, and the clauses' photos stand without them. When a clause came from a common word that is also a name ("rose") or a guess, the words follow searched as words within the clauses set by hand, the model seeing them without the names it would misread. Photo search encodes at most two texts per search besides the excluded words, and is asked once, library-wide, at the lower floor for every tier. Each item comes once; hidden items never match, and those archived or in the phone's trash only when a collection set by hand looks there.
- **Names while the library changes.** The vocabulary is read again once what it reads changes, at most every five seconds, so a sync or an analysis pass doesn't make every keystroke read every place again.
- **The first indexing.** No picture is compared until every photo was looked at once (`FirstIndexing`): the folders were listed, no details or previews are due and none is open for the image pass. Results from a part of the library would pass for all there are. `image_state.covered` in `derived.db` then keeps it over, however many photos come later, until Photo search is removed. Meanwhile words match names, and the counts the app shows include the photos still to come.
- **Pairing.** Words are compared only with the active set's vectors, through the text tower of the plan that encodes with that set's model (`AnalysisPlans.queryFor`). After a model swap Photo search can't load until the new model's set is complete and active.
- **The floor** (0.08) keeps 98.5% of exact COCO caption matches and about 80% of the photos a one-word query names, and lets 0.3% of unrelated photos through, at the end of the ranking. Among one person's or place's photos it is 0.05 (`FILTER_FLOOR`): they are already the right ones, and on COCO subsets it keeps 88% of the photos a short query names against 73%, letting 5.5% of the others in.

**The text tower's memory.** It takes about 410 MB, so it opens for a search, or when the Search screen opens (`prepare`), and closes after two minutes without a search, or at once when the app goes to the background. On a phone below Android's 6 GB memory tier, or without the headroom for it, it never runs beside the image encoder (`Towers`): it holds the image pass back, asks the Analysis stage to close the encoder it keeps idle, and opens once the encoder is closed; the image pass rests until the text tower closes. On larger phones both may be open, each within the memory checks of its own.

## Grouping faces

`PeopleRefresh.refresh` regroups from stored faces whenever faces or the user's choices change, paced by `People.start` to a tenth of the time at most while analysis adds faces.

**Neighbour lists.** Each face with a vector keeps its `FaceGraph.K` nearest with their cosines (`face_neighbor`), updated incrementally, so grouping never compares every face with every other. Vectors are stored as int8 with a scale (`Int8Vector`).

**Groups.** `FaceGroups.group` is strict, because a group holding two people costs the user a split, while two groups of one person cost only a "Same person?" answer. Good faces link only to mutual near neighbours above the profile's `link` threshold; tight groups join by average linkage above `join`; Fair faces join only a clearly best group; Poor faces are never grouped. A group keeps an earlier group's ID when it holds more than half of its faces.

**Cannot-links** block every join: two faces from one photo, faces the user confirmed for different persons, and a face the user rejected for a person whose faces are in the other group.

**Determinism.** The same faces and choices always give the same groups: faces are processed in ID order and every tie breaks by ID. `PeopleGoldenTest` pins the result on a generated library; a deliberate change rewrites its golden file.

## The user's choices always win

`People` owns the invariant that **a person is what the user said, and grouping only adds to it**. Choices are stored in `user.db` through `PersonChoices`, as operations in the choice log, so they sync and are backed up like marks. A choice names a `FaceKey`, never a detector row: the photo's `Fingerprint` and a `FaceBox` in thousandths of the upright photo, so the same key means the same face on any device and under any model.

`persons()` in `Persons.kt` places faces: confirmed faces are their person's and rejected faces never are; a group holding a person's confirmed faces becomes theirs; a lone face joins a person only when most of its nearest neighbours are theirs. The result is mirrored into the catalog's `person` and `asset_face`, which pages read. `Likeness.kt` suggests who else a person might be, comparing with the clearest faces from each year they appear in.

## Model downloads

`ModelCatalog` lists every model file Light View can fetch, each pinned by URL, size and SHA-256 in the flat `models-registry.json`. See [models.md](../developer/models.md) for the five slot contracts, `preprocessor_config.json` fields, registry schema and release checklist. `ModelFetcher` is the only code that fetches them:

- Requests and redirects go only to `ModelCatalog.HOSTS`, over HTTPS, by GET.
- `Models.install` verifies every file in a staging folder and moves the pack into place with one rename.
- What arrived stays in the staging folder, so a download resumes from it by range after a break or a dead process, until the pack installs, the user cancels or removes the component, or the pack is no longer offered. A file that fails its pin is discarded.
- Downloads are started by the user, who sees the size first, so they don't count against the daily limit or follow the mobile-data switches.
- A registry fallback is mirrors-only and keyed by SHA-256: only URLs from model entries with the bundled hash and from `mirrors[sha256]` are used, and the bytes are always checked against the bundled SHA-256 and byte size.
- Photo search has two packs, its image tower and its text tower with the tokenizer, counted together in its size and fetched together. It is searchable only once both are on; a phone with only the image pack sees the text pack as missing.
- A pack replaced by a new model's is deleted.

`ModelDownloads` keeps each download the user asked for in `ModelWants`, a file in no-backup storage, until it ends or they cancel it. It runs in a job (`ModelDownloadJobService`): on Android 14 and later a user-initiated data transfer job, told the download's size, which has no quota or time limit and must be scheduled while the app is visible; on Android 12 and 13, or when the system refuses one, an expedited job in passes of eight minutes. A job the system stops (the network lost, the phone hot) runs again when it allows, and resumes from the bytes it kept; one that breaks off while the phone stays online ends failed, and Try again resumes it. After a reboot or a dead process, a download resumes from its bytes when the system runs its job again or the app next comes to the front. A stop by the user cancels the downloads it stopped: from the notification's Stop, or from Task Manager, where either the job hears it (`STOP_REASON_USER`) or, as Android kills the process without calling the app, the engine reads the last exit when it next opens (`ApplicationExitInfo.REASON_USER_REQUESTED`). Only one download of a component is wanted at a time.

A pack is installed only once every file is present and verified. A cancel and a commit are decided under one lock: cancelling removes what the download fetched and leaves the mode as it was, unless the commit came first, when the caller learns it was done.

Removing a feature deletes its packs and its analysis (`SmartFeatures.remove`): People's faces and groups, or Photo search's vectors. The user's choices stay. Which constants to bump after changing analysis is in [re-derivation.md](../developer/re-derivation.md).

## Runtime and licences

The runtimes are format-driven: `ModelRuntime.supports(role, file)` selects `OnnxRuntime` for `.onnx` files and `LiteRtRuntime` for `.tflite` files, and `ModelRuntime.plus` dispatches each role and file accordingly. `OnnxRuntime` runs face detection, face embedding, image encoding and text encoding on ONNX Runtime for Android. Every session, here and on LiteRT, opens with two threads that never spin (`SESSION_THREADS`), the same with the app open or closed, so a session is never reopened as the app comes and goes. The text tower (4-bit weights, fp16 activations) runs on the CPU.

`LiteRtRuntime` runs `.tflite` image encoders and face embedders on LiteRT's `CompiledModel`, on the GPU at fp16 precision. The GPU session is compiled and run once on a blank image when it opens. If either fails, or a later run fails or gives values that aren't numbers, the GPU is refused: the same file runs on LiteRT's CPU for the rest of the session, that photo again included (`LiteRtModel`). `Device` gives the GPU up for good at its third refusal, or at a native crash inside a GPU call (a marker brackets each one); both last until the OS build changes, as GPU drivers come with OS updates. An accelerated encoder is held until `Device` has read what the last process died with, and after two memory exits in a row with it open. The GPU needs the vendor OpenCL libraries, which LiteRT's own manifest declares as optional.

| Model or library | Source | Licence |
|---|---|---|
| YOLO5Face face detector (`face_detector`) | deepcam-cn, converted to ONNX by Light View | GPL-3.0 |
| GhostFaceNets face recognizer (`face_recognizer`) | Mohamad Alansari and others, converted to ONNX by Light View | MIT |
| SigLIP 2 image tower (`image_encoder`) | Hugging Face, converted to LiteRT by litert-community | Apache-2.0 |
| SigLIP 2 text tower (`text_encoder`) | Hugging Face, converted to ONNX by onnx-community | Apache-2.0 |
| Tokenizer (`tokenizer`) | Hugging Face, Google's SigLIP 2 release | Apache-2.0 |
| ONNX Runtime | the complete Android package on Maven Central, its SHA-256 pinned ([release.md](../developer/release.md#onnx-runtime)) | MIT |
| LiteRT | Google Maven | Apache-2.0 |
