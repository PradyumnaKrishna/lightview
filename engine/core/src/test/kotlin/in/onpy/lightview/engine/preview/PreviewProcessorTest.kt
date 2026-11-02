// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.io.CRYPT_BLOCK_SIZE
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.testKept
import `in`.onpy.lightview.engine.work.Activity
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PreviewProcessorTest {
    private val catalog = TestCatalog()
    private val kept = testKept()
    private val source = FakeMediaSource()
    private val dir: File = Files.createTempDirectory("previews").toFile()
    private val files = PreviewFiles(File(dir, "masters"), File(dir, "thumbs"))
    private val codec = FakeCodec()

    private fun processor(
        on: TestCatalog = catalog,
        thumbVersion: Long = Previews.THUMB_VERSION,
        decoderVersion: Long = Previews.DECODER_VERSION,
        parallelFetches: Int = 3,
        activity: Activity = Activity(),
    ) = PreviewProcessor(
        on.db,
        kept,
        files,
        codec,
        activity = activity,
        thumbVersion = thumbVersion,
        decoderVersion = decoderVersion,
        parallelFetches = parallelFetches,
    )

    private suspend fun scan(on: TestCatalog = catalog) = Scanner(on.db).scan(on.sourceId, source)

    /** Background fetches take only files whose metadata is read, so most tests start here. */
    private suspend fun scanAndReadMetadata(on: TestCatalog = catalog) {
        scan(on)
        MetadataProcessor(on.db, kept, on.userData(), noZones).process(on.sourceId, source, budget = null)
    }

    private fun budgetOn(day: String, limit: Long) =
        DownloadBudget(catalog.db, limit, Clock.fixed(Instant.parse("${day}T12:00:00Z"), ZoneOffset.UTC))

    @Test
    fun `a thumbnail version bump rebuilds from masters without reading originals`() =
        runTest {
            repeat(3) { source.put("p$it.jpg") }
            scanAndReadMetadata()
            processor().fetchMasters(catalog.sourceId, source, budget = null)
            val opens = source.opens

            val report = processor(thumbVersion = Previews.THUMB_VERSION + 1).deriveThumbnails(catalog.sourceId)

            assertEquals(3, report.fromMasters)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `an original no master could be made from is tried once more by a newer decoder`() =
        runTest {
            source.put("v.jpg")
            scanAndReadMetadata()
            codec.decodes = false
            processor(decoderVersion = 1).fetchMasters(catalog.sourceId, source, budget = null)
            val opens = source.opens
            processor(decoderVersion = 1).fetchMasters(catalog.sourceId, source, budget = null)
            assertEquals(opens, source.opens, "a failure is final for its decoder version")

            codec.decodes = true
            val report = processor(decoderVersion = 2).fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(1, report.kept)
        }

    @Test
    fun `a rebuilt catalog finds kept masters without reading originals`() =
        runTest {
            source.put("p.jpg")
            scanAndReadMetadata()
            processor().fetchMasters(catalog.sourceId, source, budget = null)
            val opens = source.opens

            val rebuilt = TestCatalog()
            scanAndReadMetadata(rebuilt)
            val report = processor(rebuilt).fetchMasters(rebuilt.sourceId, source, budget = null)

            assertEquals(1, report.alreadyKept)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `fetches side by side never overshoot the budget, and the next day resumes`() =
        runTest {
            // Larger than a block, so each fetch reads past the header metadata kept:
            // about 134 KB each, so two fit in a day's 300 KB and three would not.
            repeat(3) { source.put("p$it.jpg", size = 200_000) }
            scanAndReadMetadata()

            val day1 = budgetOn("2025-08-01", limit = 300_000)
            val first = processor(parallelFetches = 3).fetchMasters(catalog.sourceId, source, day1)
            val day2 = budgetOn("2025-08-02", limit = 300_000)
            val second = processor(parallelFetches = 3).fetchMasters(catalog.sourceId, source, day2)

            assertEquals(2 to StopReason.BudgetSpent, first.kept to first.stop)
            assertTrue(day1.usedToday() <= 300_000, "used ${day1.usedToday()}")
            assertEquals(1 to StopReason.Done, second.kept to second.stop)
        }

    @Test
    fun `a dropped connection leaves the item pending with nothing kept`() =
        runTest {
            source.put("p.jpg", size = 200_000)
            scanAndReadMetadata()
            source.failingReads["p.jpg"] = SourceError.Offline

            val failed = processor().fetchMasters(catalog.sourceId, source, budget = null)
            source.failingReads.clear()
            val retried = processor().fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(StopReason.SourceUnavailable(SourceError.Offline), failed.stop)
            assertEquals(0, failed.kept)
            assertEquals(1, retried.kept)
        }

    @Test
    fun `a file that cannot be read waits out its backoff while the rest continue`() =
        runTest {
            source.put("good1.jpg")
            source.put("good2.jpg")
            // Newest, so tried first; larger than the header block metadata kept.
            source.put("bad.jpg", size = 200_000, modifiedAt = Instant.parse("2025-01-01T00:00:00Z"))
            scanAndReadMetadata()
            source.failingReads["bad.jpg"] = SourceError.ReadFailed

            val first = processor().fetchMasters(catalog.sourceId, source, budget = null)
            val opens = source.opens
            val again = processor().fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(Triple(StopReason.Done, 2, 1), Triple(first.stop, first.kept, first.skipped))
            assertEquals(opens, source.opens)
            assertEquals(StopReason.Done, again.stop)
        }

    @Test
    fun `each download is reported with its file and the bytes it read`() =
        runTest {
            source.put("2024/p.jpg", size = 200_000)
            scanAndReadMetadata()
            val activity = Activity()

            processor(activity = activity).fetchMasters(catalog.sourceId, source, budget = null)

            val done = activity.snapshot().recent.single()
            // The header block metadata kept is not read again.
            val expected = 200_000L - CRYPT_BLOCK_SIZE
            assertEquals(
                listOf("p.jpg", Activity.Outcome.Done, expected, expected),
                listOf(done.work.name, done.outcome, done.work.bytesRead, done.work.totalBytes),
            )
        }

    @Test
    fun `a preview scope fetches only items captured since its start`() =
        runTest {
            // Not photos the extractor can read, so each is dated by its file time.
            source.put("recent.jpg", modifiedAt = Instant.parse("2025-06-01T00:00:00Z"))
            source.put("old.jpg", modifiedAt = Instant.parse("2019-06-01T00:00:00Z"))
            scanAndReadMetadata()

            val since = Instant.parse("2025-01-01T00:00:00Z").toEpochMilli()
            val report = processor().fetchMasters(catalog.sourceId, source, budget = null, since = since)

            assertEquals(1 to StopReason.Done, report.kept to report.stop)
        }

    @Test
    fun `a file moved while the catalog was rebuilt reuses its kept master`() =
        runTest {
            source.put("inbox/p.jpg", size = 200_000)
            scanAndReadMetadata()
            processor().fetchMasters(catalog.sourceId, source, budget = null)

            source.move("inbox/p.jpg", "2024/p.jpg")
            val rebuilt = TestCatalog()
            scanAndReadMetadata(on = rebuilt)
            val report = processor(on = rebuilt).fetchMasters(rebuilt.sourceId, source, budget = null)

            assertEquals(0 to 1, report.kept to report.alreadyKept)
        }

    @Test
    fun `downloads several originals at once`() =
        runTest {
            source.put("a.jpg", size = 200_000)
            source.put("b.jpg", size = 200_000)
            scanAndReadMetadata()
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

            val report = processor(parallelFetches = 2).fetchMasters(catalog.sourceId, overlapping, budget = null)

            assertEquals(2, report.kept)
        }

    // Three whole photos side by side, with the screen's fetches beside them, ran the app out of memory.
    @Test
    fun `downloads hold no more whole photos in memory than there is room for`() =
        runTest {
            repeat(3) { source.put("p$it.jpg", size = 600_000) }
            scanAndReadMetadata()
            val overlap = OverlapCodec()

            PreviewProcessor(
                catalog.db,
                kept,
                files,
                overlap,
                parallelFetches = 3,
                maxPrefetchBytes = 700_000,
                prefetchMemoryBytes = 1_300_000,
            ).fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(3, overlap.decoded.get())
            assertEquals(2, overlap.most.get())
        }

    @Test
    fun `background fetches wait for metadata`() =
        runTest {
            source.put("p.jpg")
            scan()

            val before = processor().fetchMasters(catalog.sourceId, source, budget = null)
            MetadataProcessor(catalog.db, kept, catalog.userData(), noZones).process(catalog.sourceId, source, null)
            val after = processor().fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(0, before.kept)
            assertEquals(1, after.kept)
        }

    @Test
    fun `a fetch after metadata does not download the kept header again`() =
        runTest {
            val photo = testJpeg("2025:07:14 18:32:10", padding = 4 * 1024 * 1024)
            source.put("p.jpg", photo)
            scanAndReadMetadata()

            val report = processor().fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(photo.size.toLong() - CRYPT_BLOCK_SIZE, report.bytesRead)
        }

    @Test
    fun `a RAW file's master reads only its embedded preview, turned as the photo`() =
        runTest {
            val raw = testDng(previewJpeg(6000, 4000, size = 600_000), orientation = 6)
            source.put("p.dng", raw)
            scanAndReadMetadata()

            val report = processor().fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(1, report.kept)
            assertTrue(report.bytesRead < raw.size / 5, "read ${report.bytesRead} of ${raw.size} bytes")
            assertEquals(6, codec.previewInputs.single().orientation)
        }

    @Test
    fun `a photo whose preview is too small for a master is read whole`() =
        runTest {
            val raw = testDng(previewJpeg(1024, 683, size = 100_000))
            source.put("p.dng", raw)
            scanAndReadMetadata()

            val report = processor().fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(1, report.kept)
            assertTrue(report.bytesRead >= raw.size - CRYPT_BLOCK_SIZE, "read ${report.bytesRead} of ${raw.size} bytes")
            assertEquals(0, codec.previewInputs.size)
        }

    @Test
    fun `embedded previews give thumbnails without downloading`() =
        runTest {
            source.put("p.jpg", testJpeg("2025:07:14 18:32:10", thumbnail = ByteArray(3_000) { 7 }))
            scan()
            MetadataProcessor(
                catalog.db,
                kept,
                catalog.userData(),
                noZones,
            ).process(catalog.sourceId, source, budget = null)
            val opens = source.opens

            val report = processor().deriveThumbnails(catalog.sourceId)

            assertEquals(1, report.fromEmbedded)
            assertEquals(opens, source.opens)
            assertEquals(3_000, codec.embeddedInputs.single().size)
        }

    @Test
    fun `opening an item reads it despite a spent budget and keeps its master`() =
        runTest {
            source.put("p.jpg", size = 2_000)
            scan()
            val spent = budgetOn("2025-08-01", limit = 1).apply { record(1) }
            val metered = MeteredMediaSource(source, spent)
            val id = catalog.assetAt("p.jpg")!!.id

            val opened = processor().openMaster(id) { metered }
            val again = processor().openMaster(id) { metered }

            assertIs<OpenedMaster.Ready>(opened)
            assertEquals(2_001, spent.usedToday())
            assertIs<OpenedMaster.Ready>(again)
            assertEquals(1, source.opens)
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
            ThumbnailResult.Encoded(EncodedImage(ByteArray(10), 320, 240), ByteArray(25))
    }

    /** Reads the whole original (as a decoder would) and returns a small fake image. */
    private class FakeCodec : PreviewCodec {
        /** False: every original reads fine but gives no image, as for an unsupported format. */
        var decodes = true
        val embeddedInputs = mutableListOf<ByteArray>()
        val previewInputs = mutableListOf<MasterInput.Preview>()

        override fun master(input: MasterInput): MasterResult {
            if (input is MasterInput.Preview) {
                previewInputs += input
                return MasterResult.Encoded(EncodedImage(ByteArray(100), 1440, 1080))
            }
            val file = (input as MasterInput.Original).file
            val buffer = ByteBuffer.allocate(file.size.toInt())
            try {
                while (buffer.hasRemaining() && file.read(buffer.position().toLong(), buffer) > 0) Unit
            } catch (e: SourceException) {
                return MasterResult.SourceFailed(e.error)
            }
            if (!decodes) return MasterResult.Undecodable("No frame")
            return MasterResult.Encoded(EncodedImage(ByteArray(100), 1440, 1080))
        }

        override fun thumbnail(input: ThumbnailInput): ThumbnailResult {
            if (input is ThumbnailInput.Embedded) embeddedInputs += input.bytes
            return ThumbnailResult.Encoded(EncodedImage(ByteArray(10), 320, 240), ByteArray(25))
        }
    }
}
