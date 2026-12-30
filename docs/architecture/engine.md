# The engine

This page explains the engine's Gradle modules, and the groups of packages inside the core: what each owns and the invariant it keeps. Read the [architecture overview](README.md) first.

Failures are classified once, where they enter (a cloud call, media bytes, an Android API), and travel inward as typed results such as `Listing.Failed`, `TagReadResult.SourceFailed` or `Inferred`, not as exceptions.

## Modules

```
engine/
  common/   pure JVM   what every module uses: Basics, Logger, Json, Bytes, AtomicFile, Streams, Today,
                       Preference, Placement, SecretStore, EngineInternal
  source/   pure JVM   the source contract and PhoneSource; crypt/ (rclone crypt); drive/ (the Drive client)
  media/    pure JVM   tags/, preview/, places/: a file's bytes turned into tags, previews and places
  models/   pure JVM   the model packs, their downloads, and the ports the inference runtimes implement
  core/     pure JVM   Engine and the groups that hold the databases, background work and every feature
  ml/       Android    ONNX Runtime and LiteRT behind the models' ports
  android/  Android    LightViewEngine: Android as the core's platform, and background work's jobs
```

```
common ← source ← media
common ← models ← ml
common, source, media, models ← core ← android ← app
```

Each package lives in one module, so a package's name says where it is. The parsers, the source contract and the model packs build apart from the databases and the pipeline, and the compiler, not a test, keeps them from reaching up. The core declares the four lower modules `api`, as its own public types use theirs; `engine/android` declares the core `api`, and the app depends on `engine/android` alone. `engine/ml` depends on `models` alone, so the runtimes see no database or feature.

Each JVM module has its own tests and test fixtures: `./gradlew :engine:source:test` runs the source's. The core's architecture tests read every module's sources.

### What a module makes public for the others

Kotlin's `internal` stops at a module. A declaration that another engine module needs, but no host may use, is public and carries `@EngineInternal` (`common/EngineInternal.kt`), an opt-in that fails the build unless the caller opts in. The root build opts the engine's JVM modules in; `engine/android`, `engine/ml` and `app/android` never do, and `EngineInternalArchitectureTest` holds that. So a host can't install a model pack without the licence acceptance (`Models`, `ModelFetcher`, `CommitGate`), or send an authenticated Drive request (`DriveHttp`). The others are helpers: `hmac`, `diskFullIn`, `Today`, `Preference`, `readUpTo`, `InMemoryFile`, `PhoneSource`'s `idOf` and `locatorOf`, and `Boxes15`'s `iou`.

## The core's groups

All packages live under `in.onpy.lightview.engine`. `LayerArchitectureTest` holds the order below: a package imports from its own group or a lower one, the lower modules counting as the lowest groups, and the root package, which builds the engine, sits above them all.

### `common`

Plumbing with no engine import. `Basics` is what every part uses: the clock, the zone, elapsed time, the log and the IO dispatcher. `SecretStore` is the port for what the platform seals; `Preference` is one area's part of the saved settings; `AtomicFile` and `replaceThrough` write a file whole or not at all.

### `source`

**`source`** owns the only contract that touches cloud data. `MediaSource` has `list`, `open` and `probe`, and nothing else. `SourceFile` reads by position, because metadata often sits at both ends of a file and crypt decrypts independent blocks. `BlockFile` reads originals in 64 KiB blocks and batches missing runs into one range request. `PhoneSource` implements `MediaSource` and `ChangeFeed` over the `PhoneMedia` port, Android's media store.

- `SourceError.perFile` separates a bad file from a bad source; `cause` groups errors by what the user can do.
- A read that receives nothing for the stall limit fails, so one stuck file never holds up a pass.
- `Listing.Listed.complete` is false when some entries could not be described; nothing in that folder may then be marked missing.

**`source.crypt`** reads rclone crypt remotes. `CryptConfig.parse` imports only the crypt section of an `rclone.conf`, and `CryptSource` wraps any `MediaSource`. Entries that don't decrypt are skipped, as rclone does, but a listing where nothing decrypts fails as `KeyMismatch`: with wrong keys, an empty listing would otherwise hide the whole library. `ConfigCheck` proves a config by decrypting a real block, since names decode under any password.

**`source.drive`** is the Drive v3 client. `DriveSource` implements `MediaSource` and `ChangeFeed`, with Drive file IDs as locators so moves and renames keep them, and `DriveSource.classify` turns an HTTP status and reason into a `SourceError`. `DriveHttp` sends authenticated requests, refreshing a refused token once; `DrivePacer` slows every request when Drive asks, as rclone does. `DriveFolders` lists folders for the picker.

The contract imports neither crypt nor Drive, and they don't import each other (`LayerArchitectureTest`), so a provider becomes its own module by moving its files.

### `media`

**`media.tags`** turns header bytes into tags. `TagReader` extracts raw tags with metadata-extractor, plus `IsoBoxes` for HEIF and ISO media facts it doesn't expose, and parses only the part of a file that holds metadata (`ParsedPart`). `MediaTags` is the only place that tolerates malformed tag text. `MediaRules` turns tags into dates, sizes, offsets and places.

**`media.preview`** holds the `PreviewCodec` port and the preview format's versions (`Previews`). `LargePreview` and `EmbeddedPreview` find previews inside RAW and JPEG files so only a byte range is read.

**`media.places`**: `Places` is the GeoNames table in 1° cells, read through the `PlaceSource` port and loaded only for a naming pass.

`MediaPorts` gathers the two ports. The module has no database: what it reads is kept and catalogued by the core.

### `models`

`ModelCatalog` lists every model pack Light View can fetch, each file pinned by URL, size and SHA-256, and the hosts they come from (`ModelCatalog.HOSTS`). `ModelFetcher` is the only code that fetches them, by GET, from those hosts only. `Models` installs a pack only when every file matches its pinned hash, moving it into place with one rename, and only through the caller's `CommitGate`, so a cancelled download installs nothing.

`Ports.kt` declares what the runtimes implement: `ModelRuntime` and its roles (`FaceDetector`, `FaceEmbedder`, `ImageEncoder`, `TextEncoder`), `PixelDecoder`, and `Inferred`, a run's result. `Boxes15` decodes the face detector's `[N, 15]` output, and `PreprocessorConfig` parses Hugging Face `preprocessor_config.json`.

### `data`

The stores, and the identities they are keyed by.

| Package | Owns | Invariant |
|---|---|---|
| `data.db` | opening every database (`Catalog.kt`), `LocalFiles` (every on-phone directory), `LocalStorage` (pauses work when free space runs low) | see [databases.md](databases.md) |
| `data.kept` | `kept.db` through `KeptStore`, and the preview files beside it | kept data is never rebuilt, only dropped on the user's word |
| `data.choices` | `user.db` through `Choices`: marks, folder and person choices | `ChoiceLog` is the only writer of the log (`ChoiceLogArchitectureTest`); every change is an operation in a log, keyed by `Fingerprint` or `FaceKey`, never by catalog IDs |
| `data.identity` | `Fingerprint`, `FaceKey`, `ContentKey` | a moved or renamed file keeps its identity |

SQLDelight's generated packages (`catalog`, `kept`, `user`, `derived`) count as `data`.

### `work`

The background work, in lanes ([overview](README.md#background-work)). `Lanes` runs one `Pipeline` loop per `Lane`, and `Turns` lets the heavy ones take turns. Each stage's needs are on `StageId`; the user's switches are `Rules`, and `Gate` holds a stage until they allow it. A stage that throws becomes `Slice.Problem` and is held back with a doubling backoff, so one bug neither crashes the app nor eats every run. `nextRequest` in `FollowUp.kt` merges every lane's follow-up runs.

- `WorkRequests` is how the rest of the engine asks for work. Only `work` and the root take the lanes' machinery (`Lanes`, `WorkLoop`, `NowActions`, the scheduler's roles) and only `WorkPorts` takes the whole `Scheduler` (`LayerArchitectureTest`).
- `StageRunner` owns what every downloading stage must get right. `WorkAttempts` counts an attempt before any read, so content that kills the process still uses up its attempts. `Derivations` records which version made each derived row.
- **`work.budget`** holds `DownloadBudget`, the daily data limit for background work. Each background read reserves its expected bytes first and settles for what it received; only `work.budget` and `StageRunner` reserve (`SyncArchitectureTest`). The user's own reads go through `MeteredMediaSource`: counted, never limited.
- `WorkLoop` runs the lanes while the app is open, one loop each and no job quota, and all at once for jobs in the background. `NowActions` handles "index now" and the like: it asks for mobile-data consent where needed and starts a user-initiated job whose stages run through the pause once (`PauseGrant`), which Android allows only from the visible app. `OwnerReadGate` makes background work yield to the user's reads before each next file.

### `library`

The library in the cloud and on the phone, from listing to previews.

- **`library.connections`**: `Auth` and `Accounts`, the signed-in Google accounts and the folders that read through each; `CryptConfigs`, the rclone crypt configs imported here, kept as one secret; `Sources`, which builds each folder's source from its account and config.
- **`library.folders`**: `Folders` adds, shows and hides folders.
- **`library.scan`**: `Scanner`, described in the [overview](README.md#from-a-file-in-the-cloud-to-a-tile-on-screen), with `Sweep`, `SweepGuard` and `Feed`; `WalkStage`. The phone's own photos are indexed apart, by `PhoneIndex`.
- **`library.details`**: `MetadataProcessor` and `DetailsStage` turn tag dumps into catalog facts. `PlaceProcessor` names each photo after its nearest place, records the cities whose area or nearby ring holds it (a city's area grows with its population, so a photo named after a suburb is inside its city) and the country, region and district codes a search matches exactly, and reads no files.
- **`library.previews`** makes masters (one large preview per item, kept) and thumbnails (rebuilt from masters). `KeptMasters` keeps a master's file and `kept.db` row before the catalog records it; `Masters` claims each original while fetching so the worker and the viewer never download it twice, `MasterReader` reads it, and `Thumbnails` makes tiles from kept data only.
- **`library.tidy`**: `Retention` and `ArchivedPreviews` let gone files, unused restored data and archived previews go, and only they and the kept store itself may (`ReadOnlyArchitectureTest`); `Repairs` does repairs through the stages that own the data; `DeriveStage` and `TidyStage`.

`WalkStage`, `DetailsStage`, `DeriveStage`, `PreviewsStage` and `TidyStage` run over one `LibraryWork`: the folders in the cloud, what is left, how a slice ends.

### `smart`

On-device analysis over kept masters only: [smart-features.md](smart-features.md). `smart.analysis` runs the passes (`Analysis`) and holds the plans that tie the packs to them (`AnalysisPlans`); `smart.people`, `smart.photosearch` and `smart.derived` hold People, Photo search and `derived.db`. `SmartFeatures` is the one place a component changes, and `ModelDownloads` runs the downloads the user asked for. `SmartPorts` gathers the ports `engine/ml` and `engine/android` implement, most of them declared in `models`. `SmartArchitectureTest` holds that nothing under `smart` reaches a read that downloads.

### `browse`

Each screen reads through its own object, from the catalog (and, for the phone's own items, from Android). Inside `browse`, the ports (`BrowsePorts`), then `search`, `timeline` and `viewer`, each importing nothing above it.

- **`browse.search`**: `Search` runs a search: clauses set by hand and typed words, which `Reader` reads against the library's `Vocabulary` (people, places, cameras, types, dates in words) into clauses of their own. `SearchIndex` holds the search SQL: one candidates query over the lean `search_asset` view, less what `unshown_asset` leaves out (the archive and the phone's trash too, unless a clause looks there), narrowed as far as SQL can tell by the clauses and the words left, flagging the photos the words name, and a set per clause over its rows. When the words find none of the clauses' photos, the scan runs again without them. `SearchDocs` keeps an FTS4 document per item: triggers mark changed items, and `refresh` rewrites those whose words changed before a search and after the place pass. `Search` builds the tiers and their order from those sets; only the words left go to names and Photo search's scores.
- **`browse.timeline`**: `Timeline` the timeline, folders, marks and a person's photos, and browsing by a search's clauses (through `SearchIndex`); `PeopleFaces` the faces People's pages show; `PhoneItems` the phone's own tiles, in Android's trash too. `TrashContents` reads what that trash holds now and when Android deletes each. `PhoneTrash` records the phone's own items as moved into Android's trash, back, or deleted from it, and deletes nothing that isn't in it; only `LightViewEngine.trash`, which shows Android's dialog, reaches it.
- **`browse.viewer`**: `Viewer` an item's details, the faces it shows and what opening it reads; `Exports` saving and sharing. `OwnerReadRules` holds the rules every read the user waits for keeps: counted but never limited, held on a metered network unless originals may use mobile data, and ahead of background reads.

### `backup`

`sync` and `backup.file` keep the user's choices and kept data beyond the phone: [sync-and-backup.md](sync-and-backup.md). `backup.sync.space` holds `AppData`, the only place Light View writes outside the phone, and `DriveAppData`, its Drive implementation. `backup.keys` holds the backup's keys, `backup.file` the backup file, and `DocumentVersion` the version rules both formats share.

### `system`

- **`system.settings`**: `Settings` and `EngineSettings`, never in the catalog, which is rebuildable.
- **`system.status`**: `Status`, what the app shows of the engine's state.
- **`system.health`**: `Health` and `Issues`. `Issues` reads the same rows that decide what the pipeline works on, so the two never disagree.
- **`system.diagnostics`**: `DiagnosticsReport` and `LogFile` name no file, folder or device, so the user can share them; a failure is logged by class and stack frames, never its message.
- **`system.storage`**: `PhoneStorage`, what the app's data takes on the phone.

### The root

**`Engine`** builds every core object from a **`Platform`**, the ports it needs from the phone, in one group per part of the engine (basics, system, work, library, media, smart, backup), each declared in that part's package or module and gathered in `Platform.kt`. `EngineConfig` says where the engine reaches beyond the phone: Drive's API and the model sources, which tests and the debug build's fake Drive point elsewhere. `Engine.start` loads saved settings before any work runs and closes anything a dead process left open.

`Engine` exposes some members only `engine/android` may use (`lanes`, `work`, `phoneIndex`, `phoneTrash`), and Kotlin has no visibility for one module. So `LightViewEngine` mirrors the members a host may reach, and `FacadeArchitectureTest` lists both facades' public members, which may only shrink.

## Exceptions kept

Each limit below lists what already breaks it, and those lists only shrink:

- `system.settings` may take `LaneAsks` and `ScheduleFollowing`, as it sets what they follow (`LayerArchitectureTest`).
- Classes over ten functions (`SizeArchitectureTest`), and files that name a dispatcher outside its owners (`DispatcherArchitectureTest`), are listed with their counts.
- detekt's baselines (`config/detekt/`) hold each module's older findings, within a limit in the root `build.gradle.kts`.

## `engine/ml`

`OnnxRuntime` implements `ModelRuntime` for `.onnx` models (`OnnxFaceDetector`, `OnnxFaceEmbedder`, `OnnxImageEncoder`, `OnnxTextEncoder`), and `LiteRtRuntime` for `.tflite` models (`LiteRtImageEncoder`, `LiteRtFaceEmbedder`); `engine/android` joins them with `+`, dispatching each role and file through `ModelRuntime.supports`. Only `engine/ml` names either runtime (`RuntimeArchitectureTest`). Inputs are shaped to each model's fixed contract (packed by `Pixels.planes`), so a load or run failure is the model's, not a photo's. Native crashes are left to end the process, so `WorkAttempts` counts them.

## `engine/android`

**`LightViewEngine`** is owned by the app's `Application` through `EngineHost`. `create` opens the databases off the main thread and gives the core's `Engine` Android as its `Platform`, building each group through a builder in the Android package of the same area (`androidBasics`, `androidSystem`, `androidBrowse`, `androidSmart`, `androidBackup`). It follows the app's lifecycle and keeps what is Android's own:

- the phone watch (`PhoneWatch`), which runs `PhoneIndex` when the media store changes;
- moving the phone's photos to Android's trash and back, and deleting them from it (`trash`), through Android's dialog;
- playback, and backups written to and restored from the files the user picks (`Backups`);
- the run log, the reliability record and the diagnostics file.

**`work/`** owns JobScheduler. `EngineJobService` turns a job's start and stop into a coroutine and its cancellation; `JobIds` names every job. `WorkJobService`, `TransferJobService` and `AnalysisJobService` run the lanes (`PipelineJobService`), `PhoneJobService` indexes the phone's photos when its media store changes, `ModelDownloadJobService` downloads models and `ResumeJobService` ends a timed pause. The engine starts no foreground service.

| Port (core) | Android implementation |
|---|---|
| `MediaSource`, `ChangeFeed`, `TokenProvider` | `DriveSource` (`source`), with tokens from `DriveAccess` |
| `PhoneMedia` | `PhoneMediaStore`, read through `PhoneSource` (`source`) |
| `AppData` | `DriveAppData` (core), with the app-data token |
| `PreviewCodec`, `PlaceSource` | `AndroidPreviewCodec`, the bundled place table |
| `SecretStore`, `UnlockedSecretStore` | `KeystoreSecretStore`, `KeystoreUnlockedSecretStore` |
| `Scheduler`, `ModelJobs` | `Schedule` |
| `ModelRuntimes`, `PixelDecoder` | `OnnxRuntime` + `LiteRtRuntime` (`engine/ml`), `AndroidPixels` |
| `PhoneLoad`, `FaceImages` | `AndroidPhoneLoad`, `FaceCrops` |
| `OriginalFiles`, `DownloadNotices` | `Originals`, `OwnerDownloads` |
| `PrefsStore` | `SettingsStore` |
| `Logger` | `EngineLog` |

`DriveAuth` holds two separate grants: `drive.readonly` for media and `drive.appdata` for sync. `KeystoreSecretStore` is readable while the phone is locked, for background work; `KeystoreUnlockedSecretStore` is bound to user authentication and holds the recovery key.
