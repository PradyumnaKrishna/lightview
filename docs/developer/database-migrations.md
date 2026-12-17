# Change a database schema

This guide shows you how to change the schema of one of the engine's four databases. [databases.md](../architecture/databases.md) explains what each holds.

## Change a schema

Every database sets `verifyMigrations`, so every change needs a migration and a new snapshot.

1. Edit the `.sq` files under `engine/core/src/main/sqldelight/` (catalog), `sqldelight-kept/` (kept), `sqldelight-user/` (user) or `sqldelight-derived/` (derived).
2. Add the migration as a `.sqm` file beside the `.sq` files, named by the version it migrates from: the number of the newest snapshot in that source set's `databases/` folder (after `3.db`, add `3.sqm`).
3. Generate the new snapshot, as a command on its own:

   ```
   ./gradlew :engine:core:generateMainCatalogDatabaseSchema
   ./gradlew :engine:core:generateMainKeptDatabaseSchema
   ./gradlew :engine:core:generateMainUserDatabaseSchema
   ./gradlew :engine:core:generateMainDerivedDatabaseSchema
   ```

4. Run `./gradlew :engine:core:check`. It verifies that migrating every snapshot gives the current schema.

`kept.db` is never replaced and the user's choices in `user.db` can't be rebuilt, so their migrations keep every row: they add tables and columns, and drop only what nothing uses any more. Freeing much of `kept.db` never happens in a migration, which runs at open: Android's SQLite overwrites freed pages with zeros, so dropping a gigabyte would hold up start. The migration leaves the old table, and the Tidy stage empties it in short batches and vacuums (`KeptStore.compact`), on the charger.

## Squash the catalog's migrations

The catalog is rebuildable, so its migrations can be folded back into the `.sq` files once a release has shipped them:

1. Find the highest catalog `user_version` any build wrote: for each commit on every branch, its `CATALOG_SQUASHED` plus its highest catalog `.sqm` number plus one. Development builds may have had migrations that were folded together before release.
2. Delete the catalog's `.sqm` files and every snapshot in `sqldelight/databases/`; the `.sq` files already hold the current schema.
3. Raise `SquashedSchema.CATALOG_SQUASHED` to that version or past it, and update its KDoc.
4. Generate the new `1.db` snapshot with `./gradlew :engine:core:generateMainCatalogDatabaseSchema`, then run `./gradlew :engine:core:check`.

Every phone rebuilds its catalog once at first open, from kept data and `user.db`, with no downloads. Never squash `kept.db` or `user.db` this way.

## Don't

- Don't open SQLDelight's generated `Schema` directly; open through `CatalogSchema`, `KeptSchema`, `UserSchema` or `DerivedSchema`.
- Don't move a squash point in `SquashedSchema` to avoid writing a migration: an older `user.db` would be replaced and the user's choices lost.
