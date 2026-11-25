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
 * A database's schema as stored in `user_version`: the `.sq` files, numbered from
 * [squashed] + 1 so that a file from before the squash (versions up to [squashed]) is
 * never mistaken for one after it. Open every database with one of these, never with
 * SQLDelight's schema directly.
 *
 * A file from before the squash is never migrated. Where [replacesOlder], it is deleted and
 * created afresh by [discardIfOlder] before it is opened; otherwise it is refused.
 */
abstract class SquashedSchema(
    private val schema: SqlSchema<QueryResult.Value<Unit>>,
    private val name: String,
    private val squashed: Long,
    private val replacesOlder: Boolean,
) : SqlSchema<QueryResult.Value<Unit>> {
    override val version: Long get() = squashed + schema.version

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> = schema.create(driver)

    /**
     * Only for what does not go through [discardIfOlder]: `kept.db`, and a JDBC driver.
     *
     * @throws IllegalStateException for a file from before the squash.
     */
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
     */
    fun discardIfOlder(file: File, storedVersion: (File) -> Long?) {
        if (!replacesOlder || !file.isFile || file.length() == 0L) return
        if (storedVersion(file) !in 1..squashed) return
        for (suffix in listOf("-wal", "-shm", "-journal", "")) File(file.path + suffix).delete()
    }

    companion object {
        /** Versions of catalog, user and derived up to this are replaced at open. */
        const val SQUASHED = 2000L

        /** `kept.db` is opened as written since its squash. */
        const val KEPT_SQUASHED = 1000L
    }
}

/** The catalog's schema, from its squash point. */
object CatalogSchema : SquashedSchema(CatalogDatabase.Schema, "catalog.db", SQUASHED, replacesOlder = true)

/** The kept stores' schema, from its squash point. */
object KeptSchema : SquashedSchema(KeptDatabase.Schema, "kept.db", KEPT_SQUASHED, replacesOlder = false)

/** The user's choices' schema, from its squash point. */
object UserSchema : SquashedSchema(UserDatabase.Schema, "user.db", SQUASHED, replacesOlder = true)

/** What the Analysis stage found in photos, from its squash point. */
object DerivedSchema : SquashedSchema(DerivedDatabase.Schema, "derived.db", SQUASHED, replacesOlder = true)
