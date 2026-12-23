// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.tidy

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.TestSqliteDriver
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.data.db.ScanStatus
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.work.Pipeline
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.sql.SQLException
import java.time.Duration
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DatabaseUpkeepTest {
    private val folder = Files.createTempDirectory("derived").toFile()
    private val file = File(folder, "derived.db")
    private val disk = FillingDriver(JdbcSqliteDriver("jdbc:sqlite:${file.path}"))

    private val catalogDriver = TestSqliteDriver()
    private val kept = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val user = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val databases = Databases(catalogDriver, kept, user, disk)
    private val h = PipelineHarness(derived = databases.derived)
    private val tidy =
        TidyStage(
            h.retention(),
            h.archived(),
            h.kept,
            FakePhoneMedia(),
            DatabaseUpkeep(databases, h.clock, h.store.poorVectors::any, h.store.poorVectors::drop),
            h.clock,
        )
    private val folderId = addFolder()

    @AfterTest
    fun cleanUp() {
        disk.close()
        folder.deleteRecursively()
    }

    private class FillingDriver(private val driver: SqlDriver) : SqlDriver by driver {
        var full = false

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            if (full && sql == "VACUUM") throw SQLException("full", null, 13)
            return driver.execute(identifier, sql, parameters, binders)
        }
    }

    private fun addFolder(): Long =
        databases.catalog.transactionWithResult {
            databases.catalog.librarySourceQueries.insert("local", "/photos", "Photos", 0)
            databases.catalog.librarySourceQueries
                .lastInsertedId()
                .executeAsOne()
        }

    private fun daysAgo(days: Long): Long =
        h.clock
            .instant()
            .minus(Duration.ofDays(days))
            .toEpochMilli()

    private fun walk(daysAgo: Long, status: ScanStatus = ScanStatus.Complete): Long =
        databases.catalog.transactionWithResult {
            val runs = databases.catalog.scanRunQueries
            runs.start(folderId, daysAgo(daysAgo), null)
            val id = runs.lastInsertedId().executeAsOne()
            if (status != ScanStatus.Running) runs.finish(status, daysAgo(daysAgo), null, null, id)
            id
        }

    private fun left(vararg runs: Long): List<Long> =
        runs.filter {
            databases.catalog.scanRunQueries
                .byId(it)
                .executeAsOneOrNull() != null
        }

    private fun tidy(): Pipeline.Slice = runBlocking { tidy.slice { true } }

    private fun due(): Boolean = runBlocking { tidy.pending() } != null

    /** About 12 MB of image vectors beside 16 MB of faces'. */
    private fun analysed() {
        val q = databases.derived.derivedQueries
        databases.derived.transaction {
            repeat(3_000) { q.putImageVector("k$it", "encoder", 1, Random.nextBytes(4_000), 1.0) }
            repeat(4_000) { q.putFaceVector(it.toLong(), "comparer", Random.nextBytes(4_000), 1.0, 1.0) }
        }
    }

    @Test
    fun `a feature removed gives back its space at once, and the other keeps what it found`() {
        analysed()
        tidy()
        assertEquals(false, due())
        val before = file.length()

        h.store.forget(AnalysisKind.Image)
        tidy.featureRemoved()
        assertTrue(due())
        assertEquals(Pipeline.Slice.Done, tidy())

        assertTrue(file.length() < before * 2 / 3, "${file.length()} bytes of $before")
        assertEquals(
            4_000,
            databases.derived.derivedQueries
                .vectorIds("comparer")
                .executeAsList()
                .size,
        )
    }

    @Test
    fun `a phone too full to compact keeps the database and tries again the next day`() {
        analysed()
        h.store.forget(AnalysisKind.Image)
        val before = file.length()
        disk.full = true
        assertTrue(due())

        assertEquals(Pipeline.Slice.Done, tidy())
        assertEquals(false, due())
        assertEquals(before, file.length())

        disk.full = false
        h.clock.advance(Duration.ofDays(1))
        assertTrue(due())
        tidy()
        assertTrue(file.length() < before * 2 / 3)
    }

    @Test
    fun `compaction stopped before it starts leaves the stage due`() {
        analysed()
        h.store.forget(AnalysisKind.Image)

        assertEquals(Pipeline.Slice.More, runBlocking { tidy.slice { false } })

        assertTrue(due())
    }

    @Test
    fun `tidying refreshes the planner's statistics in every database`() {
        walk(1)
        databases.kept.putMaster(Master("k", 1, 1, 1, 1, 1, 1, null, 1))
        databases.user.userQueries.ignoreProblem("master", "k")
        databases.derived.derivedQueries.putImageVector("k", "encoder", 1, ByteArray(4), 1.0)

        tidy()

        val analysed =
            listOf(
                catalogDriver to "scan_run",
                kept to "master",
                user to "problem_ignored",
                disk to "image_embedding",
            )
        assertEquals(
            analysed.map { it.second },
            analysed
                .filter { (driver, table) ->
                    hasStatistics(driver, table)
                }.map { it.second },
        )
    }

    private fun hasStatistics(driver: SqlDriver, table: String): Boolean =
        driver
            .executeQuery(
                null,
                "SELECT 1 FROM sqlite_stat1 WHERE tbl = '$table'",
                { QueryResult.Value(it.next().value) },
                0,
            ).value

    @Test
    fun `old walks go, and recent ones stay`() {
        val old = walk(200)
        val failed = walk(150, ScanStatus.Failed)
        val recent = walk(80)
        val latest = walk(1)

        assertTrue(due())
        tidy()

        assertEquals(listOf(recent, latest), left(old, failed, recent, latest))
        h.clock.advance(Duration.ofDays(1))
        assertEquals(false, due())
    }

    @Test
    fun `an old walk something still reads stays`() {
        val runs = databases.catalog.scanRunQueries
        val found = walk(300)
        databases.catalog.sourceObjectQueries.transaction {
            catalogDriver.execute(
                null,
                "INSERT INTO source_object(source_id, locator, name, parent_path, kind, size, modified_at, " +
                    "first_seen_scan, last_seen_scan) VALUES ($folderId, 'a', 'a', '', 'photo', 1, 1, $found, $found)",
                0,
            )
        }
        val held = walk(290).also { runs.hold(5, it) }
        val unlisted = walk(280, ScanStatus.Failed)
        databases.catalog.walkQueries.addDir(unlisted, "d", "d")
        databases.catalog.walkQueries.markFailed("Offline", unlisted, "d")
        val complete = walk(270)
        val spent = walk(260, ScanStatus.Failed)
        val latest = walk(250, ScanStatus.Failed)

        tidy()

        assertEquals(
            listOf(found, held, unlisted, complete, latest),
            left(found, held, unlisted, complete, spent, latest),
        )
    }

    @Test
    fun `a day's downloads are forgotten after 90 days`() {
        val usage = databases.catalog.downloadUsageQueries
        usage.add("2025-01-01", 5)
        usage.add("2025-07-31", 7)
        assertTrue(due())

        tidy()

        assertNull(usage.bytesOn("2025-01-01").executeAsOneOrNull())
        assertEquals(7, usage.bytesOn("2025-07-31").executeAsOne())
    }
}
