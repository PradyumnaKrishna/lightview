// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.kept.CachingSourceFile
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MetadataProcessorTest {
    private val catalog = TestCatalog()
    private val keptDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val kept = openKept(keptDriver)
    private val source = FakeMediaSource()

    private val clock = MutableClock()

    private fun processor(
        on: TestCatalog = catalog,
        rulesVersion: Long = MediaRules.RULES_VERSION,
        parallelReads: Int = 4,
        stallLimit: Duration = Duration.ofSeconds(60),
    ) = MetadataProcessor(
        on.db,
        kept,
        on.userData(),
        noZones,
        clock = clock,
        deviceZone = ZoneOffset.UTC,
        rulesVersion = rulesVersion,
        parallelReads = parallelReads,
        stallLimit = stallLimit,
    )

    private suspend fun scanAndProcess(
        on: TestCatalog = catalog,
        budget: DownloadBudget? = null,
        processor: MetadataProcessor = processor(on),
    ): ProcessReport {
        Scanner(on.db).scan(on.sourceId, source)
        return processor.process(on.sourceId, source, budget)
    }

    private fun localDateTime(locator: String, on: TestCatalog = catalog): LocalDateTime {
        val id = on.assetAt(locator)!!.id
        val millis =
            on.db.browseQueries
                .details(id)
                .executeAsOne()
                .local_date_time
        return LocalDateTime.ofEpochSecond(millis / 1000, 0, ZoneOffset.UTC)
    }

    private fun budgetOn(day: String, limit: Long = 10_000_000) =
        DownloadBudget(catalog.db, limit, Clock.fixed(Instant.parse("${day}T12:00:00Z"), ZoneOffset.UTC))

    @Test
    fun `reads only the header block of a large photo`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10", offset = "+05:30", padding = 4 * 1024 * 1024))
            val budget = budgetOn("2025-08-01")

            scanAndProcess(budget = budget)

            assertEquals(LocalDateTime.parse("2025-07-14T18:32:10"), localDateTime("a.jpg"))
            assertEquals(CachingSourceFile.BLOCK_SIZE.toLong(), budget.usedToday())
        }

    @Test
    fun `a rules change re-derives from kept tags without reading files`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            scanAndProcess()
            val opens = source.opens

            val report = scanAndProcess(processor = processor(rulesVersion = MediaRules.RULES_VERSION + 1))

            assertEquals(1, report.processed)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `a rebuilt catalog finds kept data without reading files`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            scanAndProcess()
            val opens = source.opens

            val rebuilt = TestCatalog()
            scanAndProcess(on = rebuilt)

            assertEquals(opens, source.opens)
            assertEquals(LocalDateTime.parse("2025-07-14T18:32:10"), localDateTime("a.jpg", on = rebuilt))
        }

    @Test
    fun `a moved photo keeps its metadata and is not read again`() =
        runTest {
            source.put("inbox/a.jpg", testJpeg("2025:07:14 18:32:10"))
            scanAndProcess()
            val opens = source.opens

            source.move("inbox/a.jpg", "2025/a.jpg")
            val report = scanAndProcess()

            assertEquals(0, report.processed)
            assertEquals(opens, source.opens)
            assertEquals(LocalDateTime.parse("2025-07-14T18:32:10"), localDateTime("2025/a.jpg"))
        }

    @Test
    fun `stops when the daily budget is spent and continues the next day`() =
        runTest {
            listOf("a", "b", "c").forEachIndexed { i, name ->
                source.put(
                    "$name.jpg",
                    testJpeg("2025:07:1$i 10:00:00"),
                    modifiedAt = Instant.parse("2025-07-1${i}T10:00:00Z"),
                )
            }
            val oneBlock = CachingSourceFile.BLOCK_SIZE.toLong()

            // Reads side by side each reserve their block first, so only one fits on day 1.
            val day1 = scanAndProcess(budget = budgetOn("2025-08-01", limit = oneBlock))
            val day2 = scanAndProcess(budget = budgetOn("2025-08-02", limit = 10 * oneBlock))

            assertEquals(1 to StopReason.BudgetSpent, day1.processed to day1.stop)
            assertEquals(2 to StopReason.Done, day2.processed to day2.stop)
        }

    @Test
    fun `reads several files' headers at once`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            source.put("b.jpg", testJpeg("2025:07:15 18:32:10"))
            // Each file's first read waits for the other's: read one at a time, this times out.
            val bothReading = CyclicBarrier(2)
            val overlapping =
                object : MediaSource by source {
                    override fun open(locator: String, pattern: ReadPattern): SourceFile {
                        val file = source.open(locator, pattern)
                        var first = true
                        return object : SourceFile by file {
                            override fun read(position: Long, dst: ByteBuffer): Int {
                                if (first) bothReading.await(5, TimeUnit.SECONDS)
                                first = false
                                return file.read(position, dst)
                            }
                        }
                    }
                }
            Scanner(catalog.db).scan(catalog.sourceId, source)

            val report = processor(parallelReads = 2).process(catalog.sourceId, overlapping, budget = null)

            assertEquals(2, report.processed)
        }

    @Test
    fun `a dropped connection leaves the photo pending`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            source.failingReads["a.jpg"] = SourceError.Offline

            val failed = scanAndProcess()
            source.failingReads.clear()
            val retried = scanAndProcess()

            assertEquals(0 to StopReason.SourceUnavailable(SourceError.Offline), failed.processed to failed.stop)
            assertEquals(1, retried.processed)
            assertEquals(LocalDateTime.parse("2025-07-14T18:32:10"), localDateTime("a.jpg"))
        }

    @Test
    fun `a long video with its index at the end keeps its metadata`() =
        runTest {
            val video = testMp4(creationTime = Instant.parse("2024-02-03T04:05:06Z"), mediaBytes = 40 * 1024 * 1024)
            source.put("big.mp4", video)
            val budget = budgetOn("2025-08-01")

            scanAndProcess(budget = budget)

            assertEquals(LocalDateTime.parse("2024-02-03T04:05:06"), localDateTime("big.mp4"))
            assertTrue(budget.usedToday() < 1024 * 1024, "read ${budget.usedToday()} bytes")
        }

    @Test
    fun `a file that fails on its own is skipped and the rest are processed`() =
        runTest {
            source.put("new.jpg", testJpeg("2025:07:14 10:00:00"), modifiedAt = Instant.parse("2025-07-14T10:00:00Z"))
            source.put("old.jpg", testJpeg("2020:01:01 10:00:00"), modifiedAt = Instant.parse("2020-01-01T10:00:00Z"))
            source.failingReads["new.jpg"] = SourceError.ReadFailed

            val report = scanAndProcess()

            assertEquals(1 to 1, report.processed to report.skipped)
            assertEquals(StopReason.Done, report.stop)
            assertEquals(LocalDateTime.parse("2020-01-01T10:00:00"), localDateTime("old.jpg"))
        }

    @Test
    fun `an unreadable file falls back to its modified time and is not read again`() =
        runTest {
            source.put("broken.jpg", ByteArray(100) { 7 }, modifiedAt = Instant.parse("2019-05-05T12:00:00Z"))

            val first = scanAndProcess()
            val opens = source.opens
            val second = scanAndProcess()

            assertEquals(1, first.unreadable)
            assertEquals(LocalDateTime.parse("2019-05-05T12:00:00"), localDateTime("broken.jpg"))
            assertEquals(0, second.processed)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `files that keep failing do not stop the pass`() =
        runTest {
            (1..5).forEach { i ->
                val name = "bad$i.jpg"
                source.put(
                    name,
                    testJpeg("2025:07:1$i 10:00:00"),
                    modifiedAt = Instant.parse("2025-07-1${i}T10:00:00Z"),
                )
                source.failingReads[name] = SourceError.ReadFailed
            }
            source.put("old.jpg", testJpeg("2020:01:01 10:00:00"), modifiedAt = Instant.parse("2020-01-01T10:00:00Z"))

            val report = scanAndProcess()

            assertEquals(Triple(1, 5, StopReason.Done), Triple(report.processed, report.skipped, report.stop))
        }

    @Test
    fun `a file that kills the process is set aside after its attempts`() =
        runTest {
            source.put("crash.jpg", testJpeg("2025:07:14 10:00:00"), modifiedAt = Instant.parse("2025-07-14T10:00:00Z"))
            source.put("old.jpg", testJpeg("2020:01:01 10:00:00"), modifiedAt = Instant.parse("2020-01-01T10:00:00Z"))
            source.crashingReads += "crash.jpg"
            Scanner(catalog.db).scan(catalog.sourceId, source)

            repeat(WorkAttempts(catalog.db, clock).maxAttempts) {
                assertFailsWith<FakeMediaSource.SimulatedCrash> {
                    processor(parallelReads = 1).process(catalog.sourceId, source, budget = null)
                }
                // The engine opening again after the process died.
                WorkAttempts(catalog.db, clock).closeInterrupted()
                clock.advance(Duration.ofDays(2))
            }
            val report = processor(parallelReads = 1).process(catalog.sourceId, source, budget = null)

            assertEquals(StopReason.Done, report.stop)
            assertEquals(
                listOf("setAside"),
                catalog.db.workQueries
                    .problems()
                    .executeAsList()
                    .map { it.problem },
            )
        }

    @Test
    fun `a file failing while the source is down costs the file nothing`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            source.failingReads["a.jpg"] = SourceError.ReadFailed
            source.down = SourceError.Offline

            val failed = processor().process(catalog.sourceId, source, budget = null)
            source.failingReads.clear()
            source.down = null
            val retried = processor().process(catalog.sourceId, source, budget = null)

            assertEquals(StopReason.SourceUnavailable(SourceError.Offline), failed.stop)
            assertEquals(1, retried.processed)
        }

    @Test
    fun `a read that stalls is ended and counted against its file`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            // Receives nothing until closed, as a stalled network read; left alone, it
            // completes after a while.
            val stalling =
                object : MediaSource by source {
                    override fun open(locator: String, pattern: ReadPattern): SourceFile {
                        val file = source.open(locator, pattern)
                        val closed = CountDownLatch(1)
                        return object : SourceFile by file {
                            override fun read(position: Long, dst: ByteBuffer): Int {
                                if (closed.await(3, TimeUnit.SECONDS)) {
                                    throw SourceException(SourceError.ReadFailed, "Closed while reading")
                                }
                                return file.read(position, dst)
                            }

                            override fun close() = closed.countDown()
                        }
                    }
                }

            val report =
                processor(stallLimit = Duration.ofMillis(200)).process(catalog.sourceId, stalling, budget = null)

            assertEquals(1 to StopReason.Done, report.skipped to report.stop)
        }

    @Test
    fun `an ignored file is not read again once its attempts are forgotten`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            source.failingReads["a.jpg"] = SourceError.ReadFailed
            scanAndProcess()
            catalog.db.workQueries.ignoreAttempts(listOf(catalog.assetAt("a.jpg")!!.id))
            // A backup or restore forgets attempts; so did a read refunded to nothing.
            catalog.db.workQueries.forgetAttempts()
            source.failingReads.clear()
            val opens = source.opens

            val report = processor().process(catalog.sourceId, source, budget = null)

            assertEquals(0, report.processed)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `a cancelled read releases its reservation`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            val reading = CountDownLatch(1)
            val proceed = CountDownLatch(1)
            val stalling =
                object : MediaSource by source {
                    override fun open(locator: String, pattern: ReadPattern): SourceFile {
                        val file = source.open(locator, pattern)
                        return object : SourceFile by file {
                            override fun read(position: Long, dst: ByteBuffer): Int {
                                reading.countDown()
                                proceed.await(5, TimeUnit.SECONDS)
                                return file.read(position, dst)
                            }
                        }
                    }
                }
            val budget = budgetOn("2025-08-01")

            val pass = launch(Dispatchers.Default) { processor().process(catalog.sourceId, stalling, budget) }
            withContext(Dispatchers.IO) { reading.await(5, TimeUnit.SECONDS) }
            pass.cancel()
            proceed.countDown()
            pass.join()

            assertEquals(0, budget.reservedToday())
        }

    @Test
    fun `a full disk pauses the run and costs the file no attempt`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            // SQLite caps the kept store at its current size, so keeping header blocks fails with SQLITE_FULL.
            maxKeptPages(1)

            val full = processor().process(catalog.sourceId, source, budget = null)
            maxKeptPages(1_000_000)
            val resumed = processor().process(catalog.sourceId, source, budget = null)

            assertIs<StopReason.LocalResource>(full.stop)
            // Due at once, with no backoff waited out: the pause counted no attempt.
            assertEquals(1, resumed.processed)
        }

    private fun maxKeptPages(pages: Int) {
        keptDriver.executeQuery(null, "PRAGMA max_page_count = $pages", { QueryResult.Value(Unit) }, 0)
    }
}
