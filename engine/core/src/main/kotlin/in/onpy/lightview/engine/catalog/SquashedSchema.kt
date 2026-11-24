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

/**
 * A database's schema as stored in `user_version`: the `.sq` files, one starting schema
 * since its migrations were squashed, numbered from [SQUASHED] + 1 so that a file from
 * before the squash (versions up to [SQUASHED]) is never mistaken for one after it. Open
 * every database with one of these, never with SQLDelight's schema directly.
 *
 * A file from before the squash is refused: Light View reads no database an earlier build
 * wrote (a catalog, `kept.db` or `user.db` from before its squash). Such a phone needs
 * a fresh install.
 */
abstract class SquashedSchema(private val schema: SqlSchema<QueryResult.Value<Unit>>, private val name: String) :
    SqlSchema<QueryResult.Value<Unit>> {
    override val version: Long get() = SQUASHED + schema.version

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> = schema.create(driver)

    /** @throws IllegalStateException for a file from before the squash. */
    override fun migrate(
        driver: SqlDriver,
        oldVersion: Long,
        newVersion: Long,
        vararg callbacks: AfterVersion,
    ): QueryResult.Value<Unit> {
        check(oldVersion > SQUASHED) { "$name version $oldVersion was written by an earlier build; install afresh" }
        return schema.migrate(driver, oldVersion - SQUASHED, newVersion - SQUASHED, *callbacks)
    }

    companion object {
        /** Versions above this are the squashed schema's: [SQUASHED] + SQLDelight's version. */
        const val SQUASHED = 1000L
    }
}

/** The catalog's schema, from its squash point. */
object CatalogSchema : SquashedSchema(CatalogDatabase.Schema, "catalog.db")

/** The kept stores' schema, from its squash point. */
object KeptSchema : SquashedSchema(KeptDatabase.Schema, "kept.db")

/** The user's choices' schema, from its squash point. */
object UserSchema : SquashedSchema(UserDatabase.Schema, "user.db")

/** What the Analysis stage found in photos; it started after the squash, at its first version. */
object DerivedSchema : SquashedSchema(DerivedDatabase.Schema, "derived.db")
