# Databases

This page explains the four databases the engine keeps, what each holds, what losing it costs, and how they are opened and migrated.

## What lives on the phone

All of it is in no-backup storage, so Android's own backup never copies it.

| Store | Schema | Holds | If lost |
|---|---|---|---|
| `catalog.db` | `CatalogSchema` | listings, metadata, preview and work state, a mirror of the user's choices for queries | rebuilt from one listing plus kept data, with no content downloads |
| `kept.db` | `KeptSchema` | what cost bandwidth: tag dumps, the fingerprints of contents, master records, and the thumbnails embedded in originals | downloaded again within the daily limit, unless a backup or sync has it |
| `user.db` | `UserSchema` | the user's choices (marks, people, folders, ignored problems), sync state | gone, unless a backup or sync has it |
| `derived.db` | `DerivedSchema` | what analysis found: faces, vectors, groups | re-analysed from kept masters; no downloads, but hours of work |

Files beside the databases follow the same split: master previews are kept, thumbnails are rebuilt, and cached originals are downloaded again when viewed. Downloaded models live in `models/` and are downloaded again on demand.

The catalog and `derived.db` hold only what can be rebuilt, so they can change shape freely. `kept.db` and `user.db` hold what can't, so writes go there first: kept data before the catalog rows that point at it, and each choice into `user.db` before its mirror in the catalog (`UserMirror.sq`), which `Choices.syncMirror` refills after a crash.

## Opening a database

Open each database only through `Databases`, or `openCatalog`, `openKept`, `openUser` or `openDerived` in `Catalog.kt`, with its schema object, never SQLDelight's generated `Schema`. On Android, `EngineDatabases` opens each file with WAL and the right foreign-key setting.

`ensureSchema` reads SQLite's `user_version`, creates or migrates the schema inside one transaction, and refuses a file newer than the app.

## Upkeep

The Tidy stage does it, on the charger, and leaves a database as it is when the phone is too full:

- `kept.db` is vacuumed once most of it is free, and `derived.db` once 8 MB of it is, such as after a smart feature is removed. The vectors of Poor faces that versions up to 0.9.3 kept leave `derived.db` first (`DerivedStore.PoorVectors`).
- Walks (`scan_run`) and daily downloads (`download_usage`) older than 90 days leave the catalog, except walks something still reads (`spent` in `ScanRun.sq`). `user.db` and `kept.db` lose no rows.
- Rows of `preview_state` and `analysis_state` whose content no file holds, as a folder removed leaves, go with their tiles (`Orphans`), once every folder was walked and every file read. Kept data and `derived.db` still hold what they were made from, so they come back with no download and no analysis. What archiving cleaned stays, as without its row it would be downloaded again.
- `PRAGMA optimize` runs on all four at the end of each pass, then `PRAGMA wal_checkpoint(TRUNCATE)`, as SQLite never shrinks the write-ahead log by itself. It also follows each vacuum.

## Squash points

`SquashedSchema` numbers each schema's versions from a squash point plus SQLDelight's own version, so a file from before the squash point is never mistaken for a later one. Such a file is never migrated:

- `catalog.db`, `user.db` and `derived.db` replace an older file: `discardIfOlder` deletes it before opening, and the engine starts that database afresh. Before an older catalog is deleted, the problems the user ignored in it are copied into `user.db` (`keepIgnoredProblems`), since older builds kept them only in the catalog.
- `kept.db` is never replaced. It migrates from its squash point, and refuses an older file.

A `user.db` lost this way takes the user's choices with it, unless a backup or sync has them.

The catalog's migrations are squashed back into its `.sq` files from time to time: its migrations and snapshots are deleted, `CATALOG_SQUASHED` is raised past every version a build wrote, and the next change starts again at `1.sqm`. Each squash rebuilds every phone's catalog once, from kept data and `user.db`, with no downloads.

## Where the schemas live

Each database has its own SQLDelight source set under `engine/core/src/main/`:

| Database | Source set | Migrations and snapshots |
|---|---|---|
| `CatalogDatabase` | `sqldelight/` | `.sqm` migrations and snapshots in `databases/`, verified |
| `KeptDatabase` | `sqldelight-kept/` | `.sqm` migrations and snapshots in `databases/`, verified |
| `UserDatabase` | `sqldelight-user/` | `.sqm` migrations and snapshots in `databases/`, verified |
| `DerivedDatabase` | `sqldelight-derived/` | `.sqm` migrations and snapshots in `databases/`, verified |

To change a schema, follow [database-migrations.md](../developer/database-migrations.md).
