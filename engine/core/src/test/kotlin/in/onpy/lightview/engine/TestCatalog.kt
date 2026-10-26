// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog

/** A fresh in-memory catalog with one registered source, for tests. */
class TestCatalog {
    val db: CatalogDatabase = openCatalog(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY))
    val sourceId: Long =
        db.transactionWithResult {
            db.librarySourceQueries.insert("local", "/fixtures", "Fixtures", 0)
            db.librarySourceQueries.lastInsertedId().executeAsOne()
        }

    fun visibleAssets(): Long = db.assetQueries.countVisible(sourceId).executeAsOne()

    fun assetAt(locator: String) = db.assetQueries.forLocator(sourceId, locator).executeAsOneOrNull()
}
