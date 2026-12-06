# Change a database schema

This guide shows you how to change the schema of one of the engine's four databases. [databases.md](../architecture/databases.md) explains what each holds.

## Change the catalog or the kept store

`CatalogDatabase` and `KeptDatabase` set `verifyMigrations`, so every change needs a migration and a new snapshot.

1. Edit the `.sq` files under `engine/core/src/main/sqldelight/` (catalog) or `sqldelight-kept/` (kept).
2. Add the migration as a `.sqm` file beside the `.sq` files, named by the version it migrates from: the number of the newest snapshot in that source set's `databases/` folder (after `3.db`, add `3.sqm`).
3. Generate the new snapshot, as a command on its own:

   ```
   ./gradlew :engine:core:generateMainCatalogDatabaseSchema
   ./gradlew :engine:core:generateMainKeptDatabaseSchema
   ```

4. Run `./gradlew :engine:core:check`. It verifies that migrating every snapshot gives the current schema.

`kept.db` is never replaced, so its migrations must keep every row: add tables and columns, never drop what was kept.

## Change the user or derived database

`UserDatabase` and `DerivedDatabase` are single starting schemas, with no migrations or snapshots. Their first change sets them up like the other two:

1. In `engine/core/build.gradle.kts`, give the database a `schemaOutputDirectory` and set `verifyMigrations` to `true`, as `CatalogDatabase` does.
2. Generate the snapshot of the current schema before your change. The task, `generateMain<User|Derived>DatabaseSchema`, exists once `schemaOutputDirectory` is set.
3. Make your change with a `.sqm` migration and a new snapshot, as above.

## Don't

- Don't open SQLDelight's generated `Schema` directly; open through `CatalogSchema`, `KeptSchema`, `UserSchema` or `DerivedSchema`.
- Don't move a squash point in `SquashedSchema` to avoid writing a migration: an older `user.db` would be replaced and the user's choices lost.
