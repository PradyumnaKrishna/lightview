// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase

/**
 * The catalog's schema as stored in `user_version`: the `.sq` files, one starting schema
 * since the squash, numbered from [SQUASHED] + 1, so that a catalog from before the
 * squash (versions [LEGACY_FIRST] to [LEGACY_FINAL]) is never mistaken for one after it.
 * Open every catalog with this, never with [CatalogDatabase.Schema] directly.
 *
 * A catalog from before the squash (an early install, or a restored backup of it or
 * of an earlier version) is converted in place as it opens ([LegacyCatalog]): every column the
 * squashed schema still has is copied over, so folders, frozen content keys and
 * processing state carry over and nothing is read from the cloud again. What
 * changed between the oldest version and the last one before the squash (views, a dropped
 * table, a new table, a column with a default) the copy covers without the old steps.
 */
object CatalogSchema : SqlSchema<QueryResult.Value<Unit>> {
    /** Versions above this are the squashed schema's: [SQUASHED] + SQLDelight's version. */
    const val SQUASHED = 1000L

    // Deprecated: LEGACY_FIRST, LEGACY_FINAL and LegacyCatalog are the pre-squash
    // catalogs' way in, for moving from earlier versions and pre-squash installs.

    /** The oldest catalog that exists anywhere. */
    const val LEGACY_FIRST = 14L

    /** The last version before the squash. */
    const val LEGACY_FINAL = 18L

    override val version: Long = SQUASHED + CatalogDatabase.Schema.version

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> = CatalogDatabase.Schema.create(driver)

    /** @throws IllegalStateException for a catalog older than [LEGACY_FIRST], which no install or backup has. */
    override fun migrate(
        driver: SqlDriver,
        oldVersion: Long,
        newVersion: Long,
        vararg callbacks: AfterVersion,
    ): QueryResult.Value<Unit> {
        var from = oldVersion
        if (from <= LEGACY_FINAL) {
            check(from >= LEGACY_FIRST) { "Catalog version $from is older than 0.3.5's; it cannot be read" }
            LegacyCatalog.convert(driver)
            from = SQUASHED + 1
        }
        if (newVersion > from) {
            CatalogDatabase.Schema.migrate(driver, from - SQUASHED, newVersion - SQUASHED, *callbacks)
        }
        return QueryResult.Unit
    }
}

/**
 * Catalogs from before the squash, converted to the squashed schema in the caller's transaction.
 *
 * Deprecated: once every install has opened a squashed catalog, a later build removes this
 * object and the legacy versions above; older catalogs and backups are then not read.
 */
internal object LegacyCatalog {
    /**
     * Rebuilds the catalog in the squashed schema, keeping every row and every column it
     * still has: views, triggers and indexes go, tables are set aside, the new schema is
     * created, the shared columns are copied, and the old tables are dropped. Foreign keys
     * are checked once, at commit.
     */
    fun convert(driver: SqlDriver) {
        driver.execute(null, "PRAGMA defer_foreign_keys = ON", 0)
        for ((type, name) in schemaObjects(driver)) {
            when (type) {
                "view", "trigger" -> driver.execute(null, "DROP ${type.uppercase()} IF EXISTS \"$name\"", 0)
                "index" -> if (!name.startsWith("sqlite_")) driver.execute(null, "DROP INDEX IF EXISTS \"$name\"", 0)
            }
        }
        val old =
            schemaObjects(driver)
                .filter { (type, name) ->
                    type == "table" && !name.startsWith("sqlite_")
                }.map { it.second }
        for (table in old) driver.execute(null, "ALTER TABLE \"$table\" RENAME TO \"$LEGACY$table\"", 0)

        CatalogDatabase.Schema.create(driver)
        for (table in old) {
            val kept = columns(driver, table)
            if (kept.isEmpty()) continue
            val shared = columns(driver, "$LEGACY$table").filter { it in kept }.joinToString { "\"$it\"" }
            if (shared.isNotEmpty()) {
                // Over the rows the new schema seeds (work_target): the old catalog's win.
                driver.execute(
                    null,
                    "INSERT OR REPLACE INTO \"$table\" ($shared) SELECT $shared FROM \"$LEGACY$table\"",
                    0,
                )
            }
        }
        for (table in old) driver.execute(null, "DROP TABLE \"$LEGACY$table\"", 0)
    }

    private fun schemaObjects(driver: SqlDriver): List<Pair<String, String>> =
        driver
            .executeQuery(null, "SELECT type, name FROM sqlite_master", { cursor ->
                val rows = mutableListOf<Pair<String, String>>()
                while (cursor.next().value) rows += cursor.getString(0)!! to cursor.getString(1)!!
                QueryResult.Value(rows)
            }, 0)
            .value

    /** [table]'s column names; empty when there is no such table. */
    private fun columns(driver: SqlDriver, table: String): List<String> =
        driver
            .executeQuery(null, "PRAGMA table_info(\"$table\")", { cursor ->
                val names = mutableListOf<String>()
                while (cursor.next().value) names += cursor.getString(1)!!
                QueryResult.Value(names)
            }, 0)
            .value

    private const val LEGACY = "legacy_"
}
