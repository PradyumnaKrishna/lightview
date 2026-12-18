// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.choices.testChoices
import `in`.onpy.lightview.engine.data.db.openCatalog
import `in`.onpy.lightview.engine.data.db.openKept
import `in`.onpy.lightview.engine.data.db.openUser
import `in`.onpy.lightview.engine.data.kept.KeptStore
import `in`.onpy.lightview.engine.media.tags.GeoPoint
import `in`.onpy.lightview.engine.user.db.UserDatabase
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

fun testKept(): KeptStore = openKept(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY))

val noZones: (GeoPoint) -> ZoneId? = { null }

fun testUser(): UserDatabase = openUser(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY))

class TestCatalog {
    /** For setting up states the engine's queries cannot reach, such as old schemas. */
    val driver = TestSqliteDriver()
    val db: CatalogDatabase = openCatalog(driver)
    val sourceId: Long = addFolder("local", "/fixtures", "Fixtures")

    fun visibleAssets(): Long = db.assetQueries.countVisible(sourceId).executeAsOne()

    fun choices(user: UserDatabase = testUser()) = testChoices(user, db).also { it.syncMirror() }

    fun assetAt(locator: String) = db.assetQueries.forLocator(sourceId, locator).executeAsOneOrNull()

    fun addFolder(kind: String, root: String = "/$kind", name: String = kind): Long =
        db.transactionWithResult {
            db.librarySourceQueries.insert(kind, root, name, 0)
            db.librarySourceQueries.lastInsertedId().executeAsOne()
        }
}

class MutableClock(var now: Instant = Instant.parse("2025-08-01T12:00:00Z")) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now

    fun advance(by: Duration) {
        now = now.plus(by)
    }
}
