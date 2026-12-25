// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.details

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.drew.imaging.FileType
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.PipelineHarness.Tuning
import `in`.onpy.lightview.engine.data.db.openKept
import `in`.onpy.lightview.engine.media.tags.MediaRules
import `in`.onpy.lightview.engine.media.tags.TagReader
import `in`.onpy.lightview.engine.media.tags.UnreadableCause
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.media.tags.testMp4
import `in`.onpy.lightview.engine.source.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.StopReason
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.budget.DownloadBudget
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
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MetadataProcessorTest {
    private val keptDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val pipeline = PipelineHarness(kept = openKept(keptDriver))
    private val source = pipeline.source
    private val catalog = pipeline.catalog

    private suspend fun listAndRead(
        on: PipelineHarness = pipeline,
        budget: DownloadBudget? = null,
        tuning: Tuning = Tuning(),
    ): PipelineHarness.PassResult {
        on.list()
        return on.readDetails(budget = budget, tuning = tuning)
    }

    private fun localDateTime(locator: String, on: PipelineHarness = pipeline): LocalDateTime {
        val id = on.catalog.assetAt(locator)!!.id
        val millis =
            on.catalog.db.browseQueries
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

            listAndRead(budget = budget)

            assertEquals(LocalDateTime.parse("2025-07-14T18:32:10"), localDateTime("a.jpg"))
            assertEquals(CRYPT_BLOCK_SIZE.toLong(), budget.usedToday())
        }

    @Test
    fun `a rules change re-derives from kept tags without reading files`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            listAndRead()
            val opens = source.opens

            val report = listAndRead(tuning = Tuning(derivations = Derivations(rules = MediaRules.RULES_VERSION + 1)))

            assertEquals(1, report.done)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `an extractor change reads again only the file types it affects`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            source.put("v.mp4", testMp4(Instant.parse("2024-02-03T04:05:06Z"), mediaBytes = 1000))
            listAndRead()
            val opens = source.opens
            val next = TagReader.EXTRACTOR_VERSION + 1

            val report =
                listAndRead(
                    tuning =
                        Tuning(
                            derivations =
                                Derivations(
                                    extractor = next,
                                    extractorChanges =
                                        mapOf(next to setOf(FileType.Mp4)),
                                ),
                        ),
                )

            assertEquals(2, report.done)
            assertEquals(opens + 1, source.opens)
        }

    @Test
    fun `a rebuilt catalog finds kept data without reading files`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            listAndRead()
            val opens = source.opens

            val rebuilt = pipeline.rebuilt()
            listAndRead(on = rebuilt)

            assertEquals(opens, source.opens)
            assertEquals(LocalDateTime.parse("2025-07-14T18:32:10"), localDateTime("a.jpg", on = rebuilt))
        }

    @Test
    fun `a moved photo keeps its metadata and is not read again`() =
        runTest {
            source.put("inbox/a.jpg", testJpeg("2025:07:14 18:32:10"))
            listAndRead()
            val opens = source.opens

            source.move("inbox/a.jpg", "2025/a.jpg")
            val report = listAndRead()

            assertEquals(0, report.done)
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
            val oneBlock = CRYPT_BLOCK_SIZE.toLong()

            // Reads side by side each reserve their block first, so only one fits on day 1.
            val day1 = listAndRead(budget = budgetOn("2025-08-01", limit = oneBlock))
            val day2 = listAndRead(budget = budgetOn("2025-08-02", limit = 10 * oneBlock))

            assertEquals(1 to StopReason.BudgetSpent, day1.done to day1.stop)
            assertEquals(2 to StopReason.Done, day2.done to day2.stop)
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
            pipeline.list()

            val report = pipeline.readDetails(overlapping, tuning = Tuning(parallel = 2))

            assertEquals(2, report.done)
        }

    @Test
    fun `a dropped connection leaves the photo pending`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            source.failingReads["a.jpg"] = SourceError.Offline

            val failed = listAndRead()
            source.failingReads.clear()
            val retried = listAndRead()

            assertEquals(0 to StopReason.SourceUnavailable(SourceError.Offline), failed.done to failed.stop)
            assertEquals(1, retried.done)
            assertEquals(LocalDateTime.parse("2025-07-14T18:32:10"), localDateTime("a.jpg"))
        }

    @Test
    fun `a long video with its index at the end keeps its metadata`() =
        runTest {
            val video = testMp4(creationTime = Instant.parse("2024-02-03T04:05:06Z"), mediaBytes = 40 * 1024 * 1024)
            source.put("big.mp4", video)
            val budget = budgetOn("2025-08-01")

            listAndRead(budget = budget)

            assertEquals(LocalDateTime.parse("2024-02-03T04:05:06"), localDateTime("big.mp4"))
            assertTrue(budget.usedToday() < 1024 * 1024, "read ${budget.usedToday()} bytes")
        }

    @Test
    fun `a file that fails on its own is skipped and the rest are processed`() =
        runTest {
            source.put("new.jpg", testJpeg("2025:07:14 10:00:00"), modifiedAt = Instant.parse("2025-07-14T10:00:00Z"))
            source.put("old.jpg", testJpeg("2020:01:01 10:00:00"), modifiedAt = Instant.parse("2020-01-01T10:00:00Z"))
            source.failingReads["new.jpg"] = SourceError.ReadFailed

            val report = listAndRead()

            assertEquals(1 to 1, report.done to report.failed)
            assertEquals(StopReason.Done, report.stop)
            assertEquals(LocalDateTime.parse("2020-01-01T10:00:00"), localDateTime("old.jpg"))
        }

    private suspend fun removeDuringRun(removedAt: String, whileReading: String) {
        source.put("new.jpg", testJpeg("2025:07:14 10:00:00"), modifiedAt = Instant.parse("2025-07-14T10:00:00Z"))
        source.put("old.jpg", testJpeg("2020:01:01 10:00:00"), modifiedAt = Instant.parse("2020-01-01T10:00:00Z"))
        source.put("older.jpg", testJpeg("2019:01:01 10:00:00"), modifiedAt = Instant.parse("2019-01-01T10:00:00Z"))
        pipeline.list()
        val removed = catalog.assetAt(removedAt)!!.id
        val removing =
            object : MediaSource by source {
                override fun open(locator: String, pattern: ReadPattern): SourceFile {
                    if (locator.endsWith(whileReading)) {
                        catalog.driver.execute(null, "DELETE FROM asset WHERE id = ?", 1) { bindString(0, removed) }
                    }
                    return source.open(locator, pattern)
                }
            }

        // One read at a time, so a file found due is removed before its own start when it is read after another.
        val report = pipeline.readDetails(removing, tuning = Tuning(parallel = 1))

        assertEquals(StopReason.Done, report.stop)
        assertEquals(0, report.failed)
    }

    @Test
    fun `a file whose asset is removed before its start is dropped and the rest are processed`() =
        runTest { removeDuringRun(removedAt = "old.jpg", whileReading = "new.jpg") }

    @Test
    fun `a file whose asset is removed during its own read is dropped and the rest are processed`() =
        runTest { removeDuringRun(removedAt = "old.jpg", whileReading = "old.jpg") }

    @Test
    fun `an unreadable file falls back to its modified time and is not read again`() =
        runTest {
            source.put("broken.jpg", ByteArray(100) { 7 }, modifiedAt = Instant.parse("2019-05-05T12:00:00Z"))

            val first = listAndRead()
            val opens = source.opens
            val second = listAndRead()

            assertEquals(1, first.unreadable)
            assertEquals(LocalDateTime.parse("2019-05-05T12:00:00"), localDateTime("broken.jpg"))
            assertEquals(0, second.done)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `bytes no reader recognises are unreadable as an unknown format`() =
        runTest {
            source.put("notes.jpg", ByteArray(100) { 7 })
            listAndRead()

            val id = catalog.assetAt("notes.jpg")!!.id
            val error =
                catalog.db.browseQueries
                    .details(id)
                    .executeAsOne()
                    .error
            assertEquals(UnreadableCause.UnknownFormat, error?.let(UnreadableCause::of))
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

            val report = listAndRead()

            assertEquals(Triple(1, 5, StopReason.Done), Triple(report.done, report.failed, report.stop))
        }

    /** [source], refusing the first [refusals] opens as Drive does once its pacer gives up. */
    private fun rateLimited(refusals: Int) =
        object : MediaSource by source {
            var left = refusals

            override fun open(locator: String, pattern: ReadPattern): SourceFile {
                synchronized(this) { if (left-- > 0) throw SourceException(SourceError.RateLimited, "Slow down") }
                return source.open(locator, pattern)
            }
        }

    @Test
    fun `a rate limit that outlasts the source's own waits stops the pass, costing no file anything`() =
        runTest {
            (1..3).forEach { source.put("p$it.jpg", testJpeg("2025:07:1$it 10:00:00")) }
            pipeline.list()

            val report = pipeline.readDetails(rateLimited(refusals = Int.MAX_VALUE))

            assertEquals(StopReason.SourceUnavailable(SourceError.RateLimited), report.stop)
            assertEquals(
                0,
                catalog.db.workQueries
                    .problems()
                    .executeAsList()
                    .size,
            )
        }

    @Test
    fun `a file that kills the process is set aside after its attempts`() =
        runTest {
            source.put("crash.jpg", testJpeg("2025:07:14 10:00:00"), modifiedAt = Instant.parse("2025-07-14T10:00:00Z"))
            source.put("old.jpg", testJpeg("2020:01:01 10:00:00"), modifiedAt = Instant.parse("2020-01-01T10:00:00Z"))
            source.crashingReads += "crash.jpg"
            pipeline.list()

            repeat(WorkAttempts(catalog.db, pipeline.clock).maxAttempts) {
                assertFailsWith<FakeMediaSource.SimulatedCrash> {
                    pipeline.readDetails(source, tuning = Tuning(parallel = 1))
                }
                // The engine opening again after the process died.
                WorkAttempts(catalog.db, pipeline.clock).closeInterrupted()
                pipeline.clock.advance(Duration.ofDays(2))
            }
            val report = pipeline.readDetails(source, tuning = Tuning(parallel = 1))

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
    fun `a crash counts against its file alone while another read is waited for`() =
        runTest {
            source.put("slow.jpg", testJpeg("2025:07:15 10:00:00"), modifiedAt = Instant.parse("2025-07-15T10:00:00Z"))
            source.put("crash.jpg", testJpeg("2025:07:14 10:00:00"), modifiedAt = Instant.parse("2025-07-14T10:00:00Z"))
            source.crashingReads += "crash.jpg"
            pipeline.list()
            val keys =
                catalog.db.assetMetadataQueries
                    .pending(catalog.sourceId, pipeline.clock.millis(), 10)
                    .executeAsList()
                    .associate { it.name to it.content_key }
            val crashing = CountDownLatch(1)
            val waitedFor =
                object : MediaSource by source {
                    override fun open(locator: String, pattern: ReadPattern): SourceFile {
                        if (locator.endsWith("crash.jpg")) {
                            crashing.countDown()
                        } else {
                            crashing.await(10, TimeUnit.SECONDS)
                            // Long enough for the crash to cancel the run while it waits for this read.
                            Thread.sleep(200)
                        }
                        return source.open(locator, pattern)
                    }
                }

            assertFailsWith<FakeMediaSource.SimulatedCrash> {
                pipeline.readDetails(waitedFor, tuning = Tuning(parallel = 2))
            }

            fun attempts(name: String) =
                catalog.db.workQueries
                    .attemptOf("metadata", keys.getValue(name))
                    .executeAsOneOrNull()
            assertEquals(1, attempts("crash.jpg"))
            assertEquals(null, attempts("slow.jpg"))
        }

    @Test
    fun `a file failing while the source is down costs the file nothing`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            pipeline.list()
            source.failingReads["a.jpg"] = SourceError.ReadFailed
            source.down = SourceError.Offline

            val failed = pipeline.readDetails(source)
            source.failingReads.clear()
            source.down = null
            val retried = pipeline.readDetails(source)

            assertEquals(StopReason.SourceUnavailable(SourceError.Offline), failed.stop)
            assertEquals(1, retried.done)
        }

    @Test
    fun `an ignored file is not read again once its attempts are forgotten`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            source.failingReads["a.jpg"] = SourceError.ReadFailed
            listAndRead()
            pipeline.issues().ignore(listOf(catalog.assetAt("a.jpg")!!.id))
            // Attempts can vanish (a read refunded to nothing); the user's ignore must outlive them.
            catalog.driver.execute(null, "DELETE FROM work_attempt", 0)
            source.failingReads.clear()
            val opens = source.opens

            val report = pipeline.readDetails(source)

            assertEquals(0, report.done)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `an ignored file is not read again after a catalog rebuild`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            source.failingReads["a.jpg"] = SourceError.ReadFailed
            listAndRead()
            pipeline.issues().ignore(listOf(catalog.assetAt("a.jpg")!!.id))
            source.failingReads.clear()
            val opens = source.opens

            listAndRead(on = pipeline.rebuilt())

            assertEquals(opens, source.opens)
        }

    @Test
    fun `a cancelled read releases its reservation`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10"))
            pipeline.list()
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
            val room = budget.roomToday()

            val pass = launch(Dispatchers.Default) { pipeline.readDetails(stalling, budget) }
            withContext(Dispatchers.IO) { reading.await(5, TimeUnit.SECONDS) }
            pass.cancel()
            proceed.countDown()
            pass.join()

            assertEquals(room, budget.roomToday() + budget.usedToday())
        }

    @Test
    fun `a full disk pauses the run and costs the file no attempt`() =
        runTest {
            source.put("a.jpg", testJpeg("2025:07:14 18:32:10", thumbnail = Random(1).nextBytes(20_000)))
            pipeline.list()
            // SQLite caps the kept store at its current size, so keeping the thumbnail fails with SQLITE_FULL.
            maxKeptPages(1)

            val full = pipeline.readDetails(source)
            maxKeptPages(1_000_000)
            val resumed = pipeline.readDetails(source)

            assertIs<StopReason.LocalResource>(full.stop)
            // Due at once, with no backoff waited out: the pause counted no attempt.
            assertEquals(1, resumed.done)
        }

    private fun maxKeptPages(pages: Int) {
        keptDriver.executeQuery(null, "PRAGMA max_page_count = $pages", { QueryResult.Value(Unit) }, 0)
    }
}
