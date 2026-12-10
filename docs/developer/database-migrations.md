# Change a database schema

This guide shows you how to change the schema of one of the engine's four databases. [databases.md](../architecture/databases.md) explains what each holds.

## Change the catalog, the kept store or the derived database

`CatalogDatabase`, `KeptDatabase` and `DerivedDatabase` set `verifyMigrations`, so every change needs a migration and a new snapshot.

1. Edit the `.sq` files under `engine/core/src/main/sqldelight/` (catalog), `sqldelight-kept/` (kept) or `sqldelight-derived/` (derived).
2. Add the migration as a `.sqm` file beside the `.sq` files, named by the version it migrates from: the number of the newest snapshot in that source set's `databases/` folder (after `3.db`, add `3.sqm`).
3. Generate the new snapshot, as a command on its own:

   ```
   ./gradlew :engine:core:generateMainCatalogDatabaseSchema
   ./gradlew :engine:core:generateMainKeptDatabaseSchema
   ./gradlew :engine:core:generateMainDerivedDatabaseSchema
   ```

4. Run `./gradlew :engine:core:check`. It verifies that migrating every snapshot gives the current schema.

`kept.db` is never replaced, so its migrations must keep every row: add tables and columns, never drop what was kept.

## Squash the catalog's migrations

The catalog is rebuildable, so its migrations can be folded back into the `.sq` files once a release has shipped them:

1. Find the highest catalog `user_version` any build wrote: for each commit on every branch, its `CATALOG_SQUASHED` plus its highest catalog `.sqm` number plus one. Development builds may have had migrations that were folded together before release.
2. Delete the catalog's `.sqm` files and every snapshot in `sqldelight/databases/`; the `.sq` files already hold the current schema.
3. Raise `SquashedSchema.CATALOG_SQUASHED` to that version or past it, and update its KDoc.
4. Generate the new `1.db` snapshot with `./gradlew :engine:core:generateMainCatalogDatabaseSchema`, then run `./gradlew :engine:core:check`.

Every phone rebuilds its catalog once at first open, from kept data and `user.db`, with no downloads. Never squash `kept.db` or `user.db` this way.

## Change the user database

`UserDatabase` is a single starting schema, with no migrations or snapshots. Its first change sets it up like the others:

1. In `engine/core/build.gradle.kts`, give it a `schemaOutputDirectory` and set `verifyMigrations` to `true`, as `CatalogDatabase` does.
2. Generate the snapshot of the current schema before your change. The task, `generateMainUserDatabaseSchema`, exists once `schemaOutputDirectory` is set.
3. Make your change with a `.sqm` migration and a new snapshot, as above. Its migrations must keep every row, as the user's choices can't be rebuilt.

## Don't

- Don't open SQLDelight's generated `Schema` directly; open through `CatalogSchema`, `KeptSchema`, `UserSchema` or `DerivedSchema`.
- Don't move a squash point in `SquashedSchema` to avoid writing a migration: an older `user.db` would be replaced and the user's choices lost.
