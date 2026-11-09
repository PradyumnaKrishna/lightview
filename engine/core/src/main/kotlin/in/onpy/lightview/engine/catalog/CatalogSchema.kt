// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.catalog

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase

/**
 * The catalog's schema as stored in `user_version`: the `.sq` files, one starting schema
 * since the migrations were squashed, numbered from [SQUASHED] + 1 so that a catalog from
 * before the squash (versions up to 18) is never mistaken
 * for one after it. Open every catalog with this, never with [CatalogDatabase.Schema]
 * directly.
 */
object CatalogSchema : SqlSchema<QueryResult.Value<Unit>> {
    /** Versions above this are the squashed schema's: [SQUASHED] + SQLDelight's version. */
    const val SQUASHED = 1000L

    override val version: Long = SQUASHED + CatalogDatabase.Schema.version

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> = CatalogDatabase.Schema.create(driver)

    /**
     * @throws IllegalStateException for a catalog from before the squash: earlier builds converted
     *   them, and only catalogs they or later builds wrote are opened.
     */
    override fun migrate(
        driver: SqlDriver,
        oldVersion: Long,
        newVersion: Long,
        vararg callbacks: AfterVersion,
    ): QueryResult.Value<Unit> {
        check(
            oldVersion > SQUASHED,
        ) { "Catalog version $oldVersion predates Light View 0.4.3; open it with 0.4.3 first" }
        return CatalogDatabase.Schema.migrate(driver, oldVersion - SQUASHED, newVersion - SQUASHED, *callbacks)
    }
}
