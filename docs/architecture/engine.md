# The engine

This page explains the engine's three Gradle modules package by package: what each owns and the invariant it keeps. Read the [architecture overview](README.md) first.

Failures are classified once, where they enter (a cloud call, media bytes, an Android API), and travel inward as typed results such as `Listing.Failed`, `TagReadResult.SourceFailed` or `Inferred`, not as exceptions.

## `engine/core`

All packages live under `in.onpy.lightview.engine`.

### Reading the cloud

**`source`** owns the only contract that touches cloud data. `MediaSource` has `list`, `open` and `probe`, and nothing else. `SourceFile` reads by position, because metadata often sits at both ends of a file and crypt decrypts independent blocks. `DriveSource` implements it, and `ChangeFeed`, over the Drive v3 API, with Drive file IDs as locators so moves and renames keep them. `PhoneSource` implements both over the `PhoneMedia` port, Android's media store.

- `DriveSource.classify` turns an HTTP status and reason into a `SourceError`. `SourceError.perFile` separates a bad file from a bad source; `cause` groups errors by what the user can do.
- A read that receives nothing for the stall limit fails, so one stuck file never holds up a pass.
- `Listing.Listed.complete` is false when some entries could not be described; nothing in that folder may then be marked missing.

**`crypt`** reads rclone crypt remotes. `CryptConfig.parse` imports only the crypt section of an `rclone.conf`, and `CryptSource` wraps any `MediaSource`. Entries that don't decrypt are skipped, as rclone does, but a listing where nothing decrypts fails as `KeyMismatch`: with wrong keys, an empty listing would otherwise hide the whole library. `ConfigCheck` proves a config by decrypting a real block, since names decode under any password.

**`budget`** holds `DownloadBudget`, the daily data limit for background work. Each background read reserves its expected bytes first and settles for what it received. The user's own reads go through `MeteredMediaSource`: counted, never limited.

**`io`** is the plumbing. `BlockFile` reads originals in 64 KiB blocks and batches missing runs into one range request; `LocalStorage` pauses work when free space runs low; `LocalFiles` names every on-phone directory.

### Indexing

**`scan`** is `Scanner`, described in the [overview](README.md#from-a-file-in-the-cloud-to-a-tile-on-screen).

**`metadata`** turns header bytes into catalog facts. `TagReader` extracts raw tags with metadata-extractor, plus `IsoBoxes` for HEIF and ISO media facts it doesn't expose. `MediaTags` is the only place that tolerates malformed tag text. `MediaRules` turns tags into dates, sizes, offsets and places.

**`preview`** makes masters (one large preview per item, kept) and thumbnails (rebuilt from masters). `KeptMasters` keeps a master's file and `kept.db` row before the catalog records it; `Masters` claims each original while fetching so the worker and the viewer never download it twice, `MasterReader` reads it, and `Thumbnails` makes tiles from kept data only. `LargePreview` and `EmbeddedPreview` find previews inside RAW and JPEG files so only a byte range is read.

**`places`**: `Places` is the GeoNames table in 1° cells, loaded only for a naming pass; `PlaceProcessor` names each photo after its nearest place, records the cities whose area or nearby ring holds it (a city's area grows with its population, so a photo named after a suburb is inside its city) and the country, region and district codes a search matches exactly, and reads no files.

### Stores

| Package | Owns | Invariant |
|---|---|---|
| `catalog` | opening every database | see [databases.md](databases.md) |
| `store` | `kept.db` through `KeptStore` | kept data is never rebuilt, only dropped on the user's word |
| `user` | `user.db` through `Choices` | `ChoiceLog` is the only writer of the log; every change is an operation in a log, keyed by `Fingerprint` or `FaceKey`, never by catalog IDs |
| `settings` | `EngineSettings` | never in the catalog, which is rebuildable |

### Running work

**`pipeline`** is the background work, in lanes ([overview](README.md#background-work)): `Lanes` runs one `Pipeline` loop per `Lane`, and `Turns` lets the heavy ones take turns. Each stage's needs are on `StageId`; the user's switches are `Rules`, and `Gate` holds a stage until they allow it. A stage that throws becomes `Slice.Problem` and is held back with a doubling backoff, so one bug neither crashes the app nor eats every run. `WalkStage`, `DetailsStage`, `DeriveStage`, `PreviewsStage` and `TidyStage` are the library's stages, over one `LibraryWork` (the folders in the cloud, what is left, how a slice ends); `Repairs` does repairs through the stages that own the data, and `Retention` and `ArchivedPreviews` let gone files, unused restored data and archived previews go; `nextRequest` in `FollowUp.kt` merges every lane's follow-up runs. The phone's own photos are indexed apart, by `scan/PhoneIndex`.

**`work`**: `WorkAttempts` counts an attempt before any read, so content that kills the process still uses up its attempts. `Derivations` records which version made each derived row.

**`WorkLoop`** runs the lanes while the app is open, one loop each and no job quota, and all at once for workers in the background. **`NowActions`** handles "index now" and the like: it asks for mobile-data consent where needed and starts a user-initiated job whose stages run through the pause once, which Android allows only from the visible app.

### Browsing and status

**`search`**: `Search` runs a search: clauses set by hand and typed words, which `Reader` reads against the library's `Vocabulary` (people, places, cameras, types, dates in words) into clauses of their own. `SearchIndex` holds the search SQL: one candidates query over the lean `shown_asset` view, narrowed as far as SQL can tell by the clauses and the words left, flagging the photos the words name, and a set per clause over its rows. When the words find none of the clauses' photos, the scan runs again without them. `SearchDocs` keeps an FTS4 document per item: triggers mark changed items, and `refresh` rewrites those whose words changed before a search and after the place pass. `Search` builds the tiers and their order from those sets; only the words left go to names and Photo search's scores.

**`library`** answers the UI from the catalog (and, for the phone's own items, from Android). Each screen reads through its own object: `Timeline` the timeline, folders, marks and a person's photos, and browsing by a search's clauses (through `SearchIndex`); `PeopleFaces` the faces People's pages show; `PhoneItems` the phone's own tiles and Android's trash; `Viewer` an item's details and the faces it shows; `Folders` adds, shows and hides folders; `Issues` reads the same rows that decide what the pipeline works on, so the two never disagree.

**`diagnostics`**: `DiagnosticsReport` and `LogFile` name no file, folder or device, so the user can share them; a failure is logged by class and stack frames, never its message.

### Sync, backup and smart features

**`sync`** and **`backup`** keep the user's choices and kept data beyond the phone: [sync-and-backup.md](sync-and-backup.md).

**`smart`** and **`smart/people`** run on-device analysis over kept masters only: [smart-features.md](smart-features.md). `SmartPorts` (`smart/SmartPorts.kt`) gathers the ports `engine/ml` and `engine/android` implement, most of them declared in `models/Ports.kt`.

## `engine/ml`

`OnnxRuntime` implements `ModelRuntime` for the face roles (`ScrfdDetector`, `ArcFaceEmbedder`) and the text encoder (`OnnxTextEncoder`), and `LiteRtRuntime` for the image encoder (`LiteRtImageEncoder`); `Engine` joins them with `+`, each role going to the runtime that has it. Only `engine/ml` names either runtime (`RuntimeArchitectureTest`). Inputs are shaped to each model's fixed contract (packed by `Pixels.planes`), so a load or run failure is the model's, not a photo's. Native crashes are left to end the process, so `WorkAttempts` counts them.

## `engine/android`

**`LightViewEngine`** is owned by the app's `Application` through `EngineHost`. `create` opens the databases off the main thread and gives the core's **`Engine`** Android as its `Platform`, the ports it needs from the phone, in one group per part of the engine (basics, system, work, library, media, smart, backup), each declared in that part's package and gathered in `Platform.kt`. `LightViewEngine` builds the groups, the larger ones through a builder in the Android package of the same area. `Engine` wires every core object; its `start` loads saved settings before any work runs and closes anything a dead process left open. `LightViewEngine` follows the app's lifecycle and keeps what is Android's own: the viewer's reads and playback, backups, the phone watch and the run log.

**`work/`** owns WorkManager and JobScheduler. `PipelineWorker` runs the lanes under WorkManager; `PipelineJobService`, `TransferJobs` and `AnalysisJobs` run them as scheduler jobs, and `PhoneJobService` indexes the phone's photos when its media store changes. `ModelDownloadJobService` and `ModelDownloadWorker` run model downloads. The engine starts no foreground service.

| Port (core) | Android implementation |
|---|---|
| `MediaSource`, `ChangeFeed`, `TokenProvider` | `DriveSource` (core), with tokens from `DriveAccess` |
| `PhoneMedia` | `PhoneMediaStore`, read through `PhoneSource` (core) |
| `AppData` | `DriveAppData` (core), with the app-data token |
| `PreviewCodec` | `AndroidPreviewCodec` |
| `SecretStore`, `UnlockedSecretStore` | `KeystoreSecretStore`, `KeystoreUnlockedSecretStore` |
| `ModelJobs` | `Schedule.modelDownloads` |
| `ModelRuntime`, `PixelDecoder` | `OnnxRuntime` + `LiteRtRuntime` (`engine/ml`), `AndroidPixels` |
| `PhoneLoad` | `AndroidPhoneLoad` |
| `Logger` | `EngineLog` |

`DriveAuth` holds two separate grants: `drive.readonly` for media and `drive.appdata` for sync. `KeystoreSecretStore` is readable while the phone is locked, for background work; `KeystoreUnlockedSecretStore` is bound to user authentication and holds the recovery key.
