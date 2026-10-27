// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.metadata.GeoPoint
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.time.ZoneId

/** A fresh in-memory kept store, kept separately so tests can rebuild the catalog around it. */
fun testKept(): KeptDatabase = openKept(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY))

val noZones: (GeoPoint) -> ZoneId? = { null }

fun testUser(): UserDatabase = openUser(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY))

/** A fresh in-memory catalog with one registered source, for tests. */
class TestCatalog {
    /** For tests that set up states the engine's queries cannot reach, such as old schemas. */
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    val db: CatalogDatabase = openCatalog(driver)
    val sourceId: Long =
        db.transactionWithResult {
            db.librarySourceQueries.insert("local", "/fixtures", "Fixtures", 0)
            db.librarySourceQueries.lastInsertedId().executeAsOne()
        }

    fun visibleAssets(): Long = db.assetQueries.countVisible(sourceId).executeAsOne()

    fun userData(user: UserDatabase = testUser()) = UserData(user, db).also { it.syncMirror() }

    fun assetAt(locator: String) = db.assetQueries.forLocator(sourceId, locator).executeAsOneOrNull()
}
