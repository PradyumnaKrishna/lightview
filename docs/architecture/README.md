# Architecture

This page explains how Light View fits together: its components, how a file in the cloud becomes a tile on screen, how background work runs, and which code enforces each rule.

Light View is a Flutter UI over a Kotlin engine. The engine indexes a library kept in cloud storage (Google Drive folders today, read plain or through rclone crypt), downloads what it needs once, and builds everything the app shows on the phone. The phone's own photos join the same library, read where they are through Android's media store.

## Components

| Path | Role | Depends on |
|---|---|---|
| `engine/common` | Plain Kotlin on the JVM: what every engine module uses (logging, JSON, bytes, files, preferences) | nothing |
| `engine/source` | The read-only source contract, the phone's media source, rclone crypt over any source, and the Drive client | `engine/common` |
| `engine/media` | Tags, previews and places, read from a source's bytes; no database | `engine/source` |
| `engine/models` | The model packs, their downloads, and the ports the inference runtimes implement | `engine/common` |
| `engine/core` | Every store, rule and pipeline stage, and `Engine`, which builds them from the platform's ports | the four modules above; nothing Android |
| `engine/ml` | ONNX Runtime and LiteRT behind the models' ports; the only native code | `engine/models` |
| `engine/android` | `LightViewEngine` (the Android platform for `Engine`), Android databases, the Keystore, sign-in, notifications, background work | `engine/core`, `engine/ml` |
| `app/android` | `LightViewApplication`, which owns the engine, and the Pigeon hosts in `host/` | `engine/android` |
| `app/lib` | The Flutter UI | the engine, only through Pigeon |

Everything that can be plain Kotlin lives in the JVM modules, so most behaviour is tested on the JVM against `FakeDrive` (in `engine/source`'s test fixtures). Android sits behind small ports that `engine/android` implements. There is one engine per process because the catalog has a single writer; Android components that start themselves (workers, job services, the content provider) reach it through `EngineHost`. [engine.md](engine.md) goes module by module, and through the core's groups.

## From a file in the cloud to a tile on screen

```
Drive ──list──▶ Scanner ──▶ catalog.db (source_object, asset)
  ├──read ranges──▶ TagReader ──▶ kept.db (tag dump) ──MediaRules──▶ metadata, places, search
  │                               └─ embedded preview ──▶ thumbnail
  └──read original──▶ Masters ──▶ master (kept) ──▶ thumbnail ──▶ Analysis ──▶ derived.db
```

**Listing.** `Scanner` brings the catalog in line with one library folder by mark and sweep. A walk lists one folder per transaction and keeps its frontier in `walk_dir`, so a killed walk resumes where it stopped. Only a walk that listed every folder may treat unseen files as missing, because absence from a partial listing proves nothing. Even then, a large sweep waits for the user (`SweepGuard`), since a truncated listing reported as success looks exactly like mass deletion, and a small one hides only files the source confirms gone (`MediaSource.probe`). Missing files are hidden, not deleted; `Retention` removes them when the user deletes them or 30 days after a complete walk found them gone. `ArchivedPreviews` takes an archived item's preview off the phone 30 days after it was archived, keeping its tile and what the catalog is rebuilt from, and asks for the preview again once it is unarchived ([Archive](../ui/archive.md)).

**The phone's photos.** `PhoneSource` presents Android's media store as one library folder whose folders are its relative paths and whose locators are the store's IDs. Its feed follows the store's generations; a `ContentObserver` asks for it while the app runs, and coming back to the app does too, as access may have changed in Settings. The feed can't name what was removed, so when fewer files are there than it expects it expires and a walk follows, which asks the store about each file it no longer finds rather than holding the sweep (`SweepGuard.PROBES_ONLY`). With only the photos the user picked readable, a probe can't tell gone from not picked, so nothing is marked missing. The folder is in `user.db` with this phone's own operations, which never sync or export: no other device can read it. `folder.on_phone` keeps its files out of downloads, kept data and backups.

**The change feed.** Walks are costly, so they run about daily. Between walks, a source that implements `ChangeFeed` is read at most every 15 minutes, and `Feed.follow` records new, changed and moved files. A removal in the feed only makes a file a suspect; only a complete listing hides it: a walk, or for the phone `Sweep.absent`.

**Details.** `MetadataProcessor` prefers a kept tag dump and reads the original's headers only without a current one, usually its first 64 KiB block. `TagReader` parses only the part of a file that holds metadata (`ParsedPart`). `kept.db` keeps a dump of every tag, the file's fingerprint and, until the item's preview is made, its embedded preview, so a grid thumbnail needs no further download. An extractor change reads again only the file types it names. `MediaRules` turns raw tags into dates, sizes and places, following Immich's server rules, with place names from the bundled GeoNames table (`Places`).

**Previews.** `Masters` makes a *master* (a large preview) from the original, or from only the byte range of a full-size JPEG the camera embedded (`LargePreview`). Masters are kept; thumbnails derive from them. Analysis reads kept masters only and never downloads ([smart-features.md](smart-features.md)).

**Browsing.** Each screen reads through its own object, from the catalog: `Timeline` every scope of items (timeline, folders, marks, a search's clauses, a person), `Search` searches and their pickers, `PeopleFaces` People's faces, `PhoneItems` the phone's tiles, in Android's trash too, which it reads from Android, `Viewer` an item's details. Each day carries a signature that changes when anything its tiles show changes, so the app reloads only the months that moved. [responsiveness.md](responsiveness.md) defines the four-layer pattern (indexed SQL and diff-only writes, engine read models, optimistic commands, and transition choreography) that keeps every screen and tap fast at scale.

Kept data is always written before catalog data, so a crash between the two costs no download. Kept data is keyed by the file as first kept (`locator|size|modified_at`), and content found again under another key is matched by `Fingerprint` (SHA-256 of the size and the first 64 KiB of plaintext), so a moved or renamed file is never downloaded twice. [databases.md](databases.md) describes each store.

## Background work

Background work runs in five `Lane`s, grouped by what they consume, each run by its own `Pipeline`, so a slice in one never holds another. Within a lane, a run takes the first stage with work that the `Gate` allows, runs it for a slice of up to a minute, then looks again from the first stage, so work the user asked for overtakes a long backfill within one file. Lanes that would fight for memory, heat or the kept store take turns (`Turns`): one at a time, in priority order, and a higher lane waiting makes the holder stop within one file; one kept waiting a day goes first. `Lanes` composes them and gives the rest of the engine one status.

| Lane | Stages, in order | Takes turns | Owner |
|---|---|---|---|
| Sync | `Keys`, `Choices`, `Copy`: key epochs, the choice log, the dated copy | no | `KeysStage`, `ChoicesStage`, `CopyStage` |
| Indexing | `Derive` (places, thumbnails, search words), `Walk`, `FetchDetails`, `Details` | no | `DeriveStage`, `WalkStage`, `FetchStage`, `DetailsStage`, `Scanner`, `MetadataProcessor` |
| Media | `FetchPreviews`, `Previews`, then `Analysis` after each of their slices, newest first | yes, first | `FetchStage`, `PreviewsStage`, `Masters`, `Analysis` |
| Backup | `Upload`: sync's packs | yes | `UploadStage` |
| Tidy | `Tidy`: long-gone files, archive expiry, compaction, unused restored data, old walk and download logs, query statistics | yes, last | `TidyStage`, `Retention`, `ArchivedPreviews`, `DatabaseUpkeep` |

Work lives in the stores, not in a queue: each stage computes what is due from the databases, so a paused or killed run leaves its work for the next. `StageRunner` owns what every downloading stage must get right. Each read reserves its bytes in `DownloadBudget` first, so parallel reads never overshoot the daily limit. Each attempt ends in exactly one of finish, fail, refund or defer (`WorkAttempts`), the last when the content can't be read now, so an outage costs no file anything, while content that crashes the process still uses up its attempts.

**The gate.** Each stage (`StageId`) says what it needs: the network or not, the mobile-data switch that allows it (`MobileData`), the least power it waits for (`Power`: a battery that isn't low, the charger, or nothing), whether it counts against the daily limit (`dailyLimited`), and whether only a scheduler job runs it. The user's switches (`Rules.of`) raise or lower a few of those: which kinds of data may use mobile data, and what waits for the charger. Before each slice and each file, `Gate.waitFor` checks the user's pause, low storage, then each of those for the stage. What the user starts (a now action, a sync command, adding the phone, unarchiving) runs its own stages through the pause once (`PauseGrant`); the rest waits. The user's own reads are counted but never refused, and background work yields to them, since every read shares one Drive rate limit (`DrivePacer`).

**The phone's own photos** are not in the pipeline. `PhoneIndex` keeps them in step with Android's media store, following its generations and walking when they can't tell what changed, and once a day; details are read from the files where they are. It downloads nothing, so it runs whenever the store changes, whatever the network, battery or pause, and never waits for the pipeline or holds it. `PhoneWatch` runs it at once from a media store observer while the process lives and from a content-trigger job (`PhoneJobService`) when it doesn't, then asks for `Derive`, and for `Analysis` when it has work, whose own job analyses the new photos in the background as soon as its conditions hold.

**Scheduling.** Only `engine/android/.../work/` names JobScheduler, which runs every background job directly. On battery Android gives a closed app a few minutes of jobs in hours, so each job runs on the terms its work allows. What the user started (adding a folder, Check now, a model download) is a user-initiated job on Android 14 and later, with no quota or ten-minute limit. Before it, it is an expedited one, which leaves the work to the app while that is open. The user's own changes go out in an expedited job that runs the Sync lane alone, queued as the app leaves. The rest shares the quota: `Schedule` keeps two periodic runs (every six hours, and one on the charger, where there is no quota) and queues follow-ups, one for each set of constraints (`JobSlots`), so a run never waits behind a stricter one. A failure that passes comes back in a follow-up of its own, ever later, and holds back no other lane. The diagnostics list each waiting job and what Android says it waits for. `AnalysisJobs` runs analysis only in a job the system starts, with the app open or closed, because some OEM process freezers stop long work inside an already running process and so it keeps one pace. While the app is open, `WorkLoop` runs one loop per lane in-process, each waiting for the shared turn when it has work; a background job runs every lane at once until its deadline. The lanes' outcomes are merged into one set of follow-up runs (`nextRequest`). Model downloads run in a job of their own (`ModelDownloadJobService`). Nothing runs in a foreground service.

## The Pigeon boundary

The contracts are in `app/pigeons/`, one file per area. Commands and queries are `@HostApi` classes implemented in `app/android/.../host/`; pushed state uses `@EventChannelApi` streams. The status stream carries a `libraryGeneration` that moves when what the library shows may have changed; providers refetch on it instead of polling. It moves at once after a quiet time and for the phone's own photos, else at most every three seconds, and a change made while the app was away shows on return. The timeline reads its newest days again first, then all of them.

Failures are classified once, where they enter the engine, into typed outcomes: a `SourceError` maps to a `Cause` grouped by what the user can do about it, and each command returns an outcome with a payload per case. Expected cases (a cancelled picker, an offline source, an unreadable file) are outcomes; exceptions are bugs. The hosts only map types. Photos cross as file paths, videos as `content://` URIs from `MediaContentProvider`.

## The Flutter app

| Layer | Holds |
|---|---|
| `domain/` | models and pure logic; no Flutter, no I/O |
| `infrastructure/engine/` | one client interface per area (`clients.dart`), each implemented by a `Pigeon*` class; `FakeEngine` and the fakes it holds implement them all |
| `providers/` | Riverpod notifiers, one file per area, owning that area's state and commands |
| `presentation/` | pages and their private widgets, one folder per area |
| `ui/` | the design system |
| `routing/` | routes and the `GoRouter` |

A command runs through `Ref.command` (`providers/command.dart`), which invalidates what it changed through the container, so it still lands after its page has closed. Pages watch providers and never refetch by themselves. The engine sends reasons as enums and the app owns their words ([strings.md](../developer/strings.md)).

## Rules and who enforces them

| Rule | Enforced by |
|---|---|
| The user's media is never modified | `MediaSource` has no write operation; the media token is `drive.readonly`; the phone's photos move only to Android's trash and back, and are deleted only from there, through its own dialogs (`PhoneMediaStore.trashRequest`), recorded by `PhoneTrash`, which only `LightViewEngine.trash` reaches; `ReadOnlyArchitectureTest` |
| The only write outside the phone is to the app folder, sealed with the library's key | `backup/sync/space/AppData` with a `drive.appdata` token; `ReadOnlyArchitectureTest` |
| Models come only from their publishers' pinned hosts, by GET | `ModelFetcher`, `ModelCatalog.HOSTS`; `ReadOnlyArchitectureTest` |
| Background downloads never pass the daily limit | `DownloadBudget`, reserved only in `work/budget/` and `StageRunner`; `SyncArchitectureTest` |
| Only the scheduler names JobScheduler | `work/Schedule`; `SchedulingArchitectureTest` |
| Only a complete walk hides files | `Scanner`, `Sweep`, `SweepGuard`; `ReadOnlyArchitectureTest` |
| Kept data and gone files' rows leave only through tidy | `Retention`, `ArchivedPreviews`; `ReadOnlyArchitectureTest` |
| Kept data is written before catalog data | `StageRunner`, `MetadataProcessor`, `KeptMasters`, `DerivedStore` |
| Re-derivation needs no downloads | `Derivations` and the stages ([re-derivation.md](../developer/re-derivation.md)) |
