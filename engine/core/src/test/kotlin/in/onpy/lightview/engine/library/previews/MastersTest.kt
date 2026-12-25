// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.previews
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.PipelineHarness.Tuning
import `in`.onpy.lightview.engine.media.preview.EncodedImage
import `in`.onpy.lightview.engine.media.preview.FakeCodec
import `in`.onpy.lightview.engine.media.preview.MasterInput
import `in`.onpy.lightview.engine.media.preview.MasterResult
import `in`.onpy.lightview.engine.media.preview.PreviewCodec
import `in`.onpy.lightview.engine.media.preview.Previews
import `in`.onpy.lightview.engine.media.preview.ThumbnailInput
import `in`.onpy.lightview.engine.media.preview.ThumbnailResult
import `in`.onpy.lightview.engine.media.preview.previewJpeg
import `in`.onpy.lightview.engine.media.preview.testDng
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.source.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.source.InMemoryFile
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.StopReason
import `in`.onpy.lightview.engine.work.budget.DownloadBudget
import `in`.onpy.lightview.engine.work.budget.MeteredMediaSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.nio.ByteBuffer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MastersTest {
    private val codec = FakeCodec()
    private val pipeline = PipelineHarness(codec = codec)
    private val source = pipeline.source
    private val catalog = pipeline.catalog

    /** Background fetches take only files whose details are read, so most tests start here. */
    private suspend fun listAndReadDetails(on: PipelineHarness = pipeline) {
        on.list()
        on.readDetails()
    }

    private fun budgetOn(day: String, limit: Long) =
        DownloadBudget(catalog.db, limit, Clock.fixed(Instant.parse("${day}T12:00:00Z"), ZoneOffset.UTC))

    @Test
    fun `a thumbnail version bump rebuilds from masters without reading originals`() =
        runTest {
            repeat(3) { source.put("p$it.jpg") }
            listAndReadDetails()
            pipeline.fetchPreviews()
            val opens = source.opens

            val report =
                pipeline.deriveThumbnails(
                    Tuning(
                        derivations =
                            Derivations(
                                thumbnails =
                                    Previews.THUMB_VERSION + 1,
                            ),
                    ),
                )

            assertEquals(3, report.fromPreviews)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `an original no master could be made from is tried once more by a newer decoder`() =
        runTest {
            source.put("v.jpg")
            listAndReadDetails()
            codec.decodes = false
            pipeline.fetchPreviews(tuning = Tuning(derivations = Derivations(decoder = 1)))
            val opens = source.opens
            pipeline.fetchPreviews(tuning = Tuning(derivations = Derivations(decoder = 1)))
            assertEquals(opens, source.opens, "a failure is final for its decoder version")

            codec.decodes = true
            val report = pipeline.fetchPreviews(tuning = Tuning(derivations = Derivations(decoder = 2)))

            assertEquals(1, report.done)
        }

    @Test
    fun `a retry keeps a kept master and tries one that could not be made`() =
        runTest {
            val tuning = Tuning()
            source.put("bad.jpg", size = 200_000)
            listAndReadDetails()
            codec.decodes = false
            pipeline.fetchPreviews(tuning = tuning)
            codec.decodes = true
            source.put("good.jpg", size = 200_000)
            listAndReadDetails()
            pipeline.fetchPreviews(tuning = tuning)
            val opens = source.opens

            pipeline.issues(tuning).retry(listOf("bad.jpg", "good.jpg").map { catalog.assetAt(it)!!.id })
            val report = pipeline.fetchPreviews(tuning = tuning)

            assertEquals(1, report.done)
            assertEquals(opens + 1, source.opens)
        }

    @Test
    fun `a rebuilt catalog finds kept masters without reading originals`() =
        runTest {
            source.put("p.jpg")
            listAndReadDetails()
            pipeline.fetchPreviews()
            val opens = source.opens

            val rebuilt = pipeline.rebuilt()
            listAndReadDetails(rebuilt)
            val report = rebuilt.fetchPreviews()

            assertEquals(1, report.alreadyDone)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `fetches side by side never overshoot the budget, and the next day resumes`() =
        runTest {
            // Two fit in a day's 300 KB and three would not.
            repeat(3) { source.put("p$it.jpg", size = 140_000) }
            listAndReadDetails()

            val day1 = budgetOn("2025-08-01", limit = 300_000)
            val first = pipeline.fetchPreviews(budget = day1, tuning = Tuning(parallel = 3))
            val day2 = budgetOn("2025-08-02", limit = 300_000)
            val second = pipeline.fetchPreviews(budget = day2, tuning = Tuning(parallel = 3))

            assertEquals(2 to StopReason.BudgetSpent, first.done to first.stop)
            assertTrue(day1.usedToday() <= 300_000, "used ${day1.usedToday()}")
            assertEquals(1 to StopReason.Done, second.done to second.stop)
        }

    @Test
    fun `a dropped connection leaves the item pending with nothing kept`() =
        runTest {
            source.put("p.jpg", size = 200_000)
            listAndReadDetails()
            source.failingReads["p.jpg"] = SourceError.Offline

            val failed = pipeline.fetchPreviews()
            source.failingReads.clear()
            val retried = pipeline.fetchPreviews()

            assertEquals(StopReason.SourceUnavailable(SourceError.Offline), failed.stop)
            assertEquals(0, failed.done)
            assertEquals(1, retried.done)
        }

    @Test
    fun `a file that cannot be read waits out its backoff while the rest continue`() =
        runTest {
            source.put("good1.jpg")
            source.put("good2.jpg")
            // Newest, so tried first.
            source.put("bad.jpg", size = 200_000, modifiedAt = Instant.parse("2025-01-01T00:00:00Z"))
            listAndReadDetails()
            source.failingReads["bad.jpg"] = SourceError.ReadFailed

            val first = pipeline.fetchPreviews()
            val opens = source.opens
            val again = pipeline.fetchPreviews()

            assertEquals(Triple(StopReason.Done, 2, 1), Triple(first.stop, first.done, first.failed))
            assertEquals(opens, source.opens)
            assertEquals(StopReason.Done, again.stop)
        }

    @Test
    fun `each download reports the bytes it read`() =
        runTest {
            source.put("2024/p.jpg", size = 200_000)
            listAndReadDetails()
            val activity = Activity(pipeline.clock)

            pipeline.fetchPreviews(tuning = Tuning(activity = activity))

            assertEquals(
                200_000L,
                activity
                    .snapshot()
                    .recent
                    .single()
                    .work.bytesRead,
            )
        }

    @Test
    fun `a preview scope fetches only items captured since its start`() =
        runTest {
            // Not photos the extractor can read, so each is dated by its file time.
            source.put("recent.jpg", modifiedAt = Instant.parse("2025-06-01T00:00:00Z"))
            source.put("old.jpg", modifiedAt = Instant.parse("2019-06-01T00:00:00Z"))
            listAndReadDetails()

            val since = Instant.parse("2025-01-01T00:00:00Z").toEpochMilli()
            val report = pipeline.fetchPreviews(since = since)

            assertEquals(1 to StopReason.Done, report.done to report.stop)
        }

    @Test
    fun `a file moved while the catalog was rebuilt reuses its kept master`() =
        runTest {
            source.put("inbox/p.jpg", size = 200_000)
            listAndReadDetails()
            pipeline.fetchPreviews()

            source.move("inbox/p.jpg", "2024/p.jpg")
            val rebuilt = pipeline.rebuilt()
            listAndReadDetails(on = rebuilt)
            val report = rebuilt.fetchPreviews()

            assertEquals(0 to 1, report.done to report.alreadyDone)
        }

    @Test
    fun `downloads several originals at once`() =
        runTest {
            source.put("a.jpg", size = 200_000)
            source.put("b.jpg", size = 200_000)
            listAndReadDetails()
            // Each original's first read waits for the other's: fetched one at a time, this times out.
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

            val report = pipeline.fetchPreviews(overlapping, tuning = Tuning(parallel = 2))

            assertEquals(2, report.done)
        }

    // Three whole photos side by side, with the screen's fetches beside them, ran the app out of memory.
    @Test
    fun `downloads hold no more whole photos in memory than there is room for`() =
        runTest {
            val overlap = OverlapCodec()
            val narrow = PipelineHarness(codec = overlap)
            repeat(3) { narrow.source.put("p$it.jpg", size = 600_000) }
            listAndReadDetails(narrow)

            narrow.fetchPreviews(
                tuning = Tuning(parallel = 3, maxPrefetchBytes = 700_000, prefetchMemoryBytes = 1_300_000),
            )

            assertEquals(3, overlap.decoded.get())
            assertEquals(2, overlap.most.get())
        }

    @Test
    fun `background fetches wait for metadata`() =
        runTest {
            source.put("p.jpg")
            pipeline.list()

            val before = pipeline.fetchPreviews()
            pipeline.readDetails()
            val after = pipeline.fetchPreviews()

            assertEquals(0, before.done)
            assertEquals(1, after.done)
        }

    @Test
    fun `a RAW file's master reads only its embedded preview, turned as the photo`() =
        runTest {
            val raw = testDng(previewJpeg(6000, 4000, size = 600_000), orientation = 6)
            source.put("p.dng", raw)
            listAndReadDetails()

            val report = pipeline.fetchPreviews()

            assertEquals(1, report.done)
            assertTrue(report.bytesRead < raw.size / 5, "read ${report.bytesRead} of ${raw.size} bytes")
            assertEquals(6, codec.previewInputs.single().orientation)
        }

    @Test
    fun `a photo whose preview is too small for a master is read whole`() =
        runTest {
            val raw = testDng(previewJpeg(1024, 683, size = 100_000))
            source.put("p.dng", raw)
            listAndReadDetails()

            val report = pipeline.fetchPreviews()

            assertEquals(1, report.done)
            assertTrue(report.bytesRead >= raw.size - CRYPT_BLOCK_SIZE, "read ${report.bytesRead} of ${raw.size} bytes")
            assertEquals(0, codec.previewInputs.size)
        }

    @Test
    fun `embedded previews give thumbnails without downloading`() =
        runTest {
            source.put("p.jpg", testJpeg("2025:07:14 18:32:10", thumbnail = ByteArray(3_000) { 7 }))
            pipeline.list()
            pipeline.readDetails()
            val opens = source.opens

            val report = pipeline.deriveThumbnails()

            assertEquals(1, report.fromEmbedded)
            assertEquals(opens, source.opens)
            assertEquals(3_000, codec.embeddedInputs.single().size)
        }

    @Test
    fun `a tile archiving cleans up while others are made stays as it is`() =
        runTest {
            // More than one batch, all found due by one look; the oldest is made last.
            val names = (0..60).map { "p$it.jpg" }
            for ((i, name) in names.withIndex()) {
                val taken = "2025:07:14 18:%02d:%02d".format(i / 60, i % 60)
                source.put(name, testJpeg(taken, padding = 0, thumbnail = ByteArray(3_000) { 7 }))
            }
            listAndReadDetails()
            val oldest = pipeline.contentKey(names.first())
            codec.onThumbnail = {
                catalog.db.previewQueries.setThumbnail(oldest, Previews.THUMB_VERSION, "master")
                catalog.db.previewQueries.cleanArchived(listOf(oldest))
            }

            val report = pipeline.deriveThumbnails()

            assertEquals(names.size - 1, report.fromEmbedded)
            assertEquals(
                "master",
                catalog.db.previewQueries
                    .stateOf(oldest)
                    .executeAsOne()
                    .thumb_tier,
            )
        }

    @Test
    fun `opening an item reads it despite a spent budget and keeps its master`() =
        runTest {
            source.put("p.jpg", size = 2_000)
            pipeline.list()
            val spent = budgetOn("2025-08-01", limit = 1).apply { record(1) }
            val metered = MeteredMediaSource(source, spent)

            val opened = pipeline.openPreview("p.jpg", metered)
            val again = pipeline.openPreview("p.jpg", metered)

            assertIs<OpenedMaster.Ready>(opened)
            assertEquals(2_001, spent.usedToday())
            assertIs<OpenedMaster.Ready>(again)
            assertEquals(1, source.opens)
        }

    @Test
    fun `an item the viewer is opening is left to it, and a pass fetches the rest`() =
        runTest {
            source.put("a.jpg", size = 200_000)
            source.put("b.jpg", size = 200_000)
            listAndReadDetails()
            val opensBefore = source.opens
            val reading = CountDownLatch(1)
            val go = CountDownLatch(1)
            // The viewer's read of a.jpg waits until the pass is done.
            val held =
                object : MediaSource by source {
                    override fun open(locator: String, pattern: ReadPattern): SourceFile {
                        val file = source.open(locator, pattern)
                        if (locator != "a.jpg") return file
                        return object : SourceFile by file {
                            override fun read(position: Long, dst: ByteBuffer): Int {
                                reading.countDown()
                                go.await(5, TimeUnit.SECONDS)
                                return file.read(position, dst)
                            }
                        }
                    }
                }
            val tuning = Tuning() // one `Masters` for both, as in the engine
            val viewer =
                Executors.newSingleThreadExecutor().submit<OpenedMaster> {
                    runBlocking { pipeline.openPreview("a.jpg", held, tuning) }
                }
            assertTrue(reading.await(5, TimeUnit.SECONDS))

            val pass = pipeline.fetchPreviews(held, tuning = tuning)
            go.countDown()

            assertEquals(1, pass.done)
            assertIs<OpenedMaster.Ready>(viewer.get(5, TimeUnit.SECONDS))
            // a.jpg was downloaded once, by the viewer.
            assertEquals(2, source.opens - opensBefore)
        }

    private class OverlapCodec : PreviewCodec {
        private val holding = AtomicInteger()
        val most = AtomicInteger()
        val decoded = AtomicInteger()

        override fun master(input: MasterInput): MasterResult {
            val whole = input is MasterInput.Original && input.file is InMemoryFile
            if (whole) most.accumulateAndGet(holding.incrementAndGet(), ::maxOf)
            Thread.sleep(100)
            if (whole) holding.decrementAndGet()
            decoded.incrementAndGet()
            return MasterResult.Encoded(EncodedImage(ByteArray(100), 1440, 1080))
        }

        override fun thumbnail(input: ThumbnailInput): ThumbnailResult =
            ThumbnailResult.Encoded(EncodedImage(ByteArray(10), 320, 240))
    }
}
