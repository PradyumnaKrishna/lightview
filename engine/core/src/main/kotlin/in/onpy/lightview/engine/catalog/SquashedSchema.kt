// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.io.File

/**
 * Numbers versions from [squashed] + 1, so a file from before the squash is never mistaken for one after it and
 * never migrated: it is replaced where [replacesOlder], else refused. Never open SQLDelight's schema directly.
 */
abstract class SquashedSchema(
    private val schema: SqlSchema<QueryResult.Value<Unit>>,
    private val name: String,
    private val squashed: Long,
    private val replacesOlder: Boolean,
) : SqlSchema<QueryResult.Value<Unit>> {
    override val version: Long get() = squashed + schema.version

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> = schema.create(driver)

    override fun migrate(
        driver: SqlDriver,
        oldVersion: Long,
        newVersion: Long,
        vararg callbacks: AfterVersion,
    ): QueryResult.Value<Unit> {
        check(oldVersion > squashed) { "$name version $oldVersion is from before this schema, which is never migrated" }
        return schema.migrate(driver, oldVersion - squashed, newVersion - squashed, *callbacks)
    }

    /**
     * Call before the file is opened.
     *
     * @param storedVersion `user_version` as SQLite reports it, which sees what is still in the WAL; the header
     *   does not. Null when unreadable, and the file is left alone.
     * @param keep reads what must outlive the file from it, of the version it reports, before it is deleted.
     */
    fun discardIfOlder(file: File, storedVersion: (File) -> Long?, keep: (File, Long) -> Unit = { _, _ -> }) {
        if (!replacesOlder || !file.isFile || file.length() == 0L) return
        val version = storedVersion(file)?.takeIf { it in 1..squashed } ?: return
        keep(file, version)
        for (suffix in listOf("-wal", "-shm", "-journal", "")) File(file.path + suffix).delete()
    }

    companion object {
        const val SQUASHED = 2000L

        /**
         * 0.7.0 and the development builds after it wrote catalogs up to 2014, through migrations since squashed back
         * into the `.sq` files.
         */
        const val CATALOG_SQUASHED = 2014L

        /** `kept.db` is never replaced: it migrates from its squash. */
        const val KEPT_SQUASHED = 1000L
    }
}

object CatalogSchema : SquashedSchema(CatalogDatabase.Schema, "catalog.db", CATALOG_SQUASHED, replacesOlder = true)

object KeptSchema : SquashedSchema(KeptDatabase.Schema, "kept.db", KEPT_SQUASHED, replacesOlder = false)

object UserSchema : SquashedSchema(UserDatabase.Schema, "user.db", SQUASHED, replacesOlder = true)

object DerivedSchema : SquashedSchema(DerivedDatabase.Schema, "derived.db", SQUASHED, replacesOlder = true)
