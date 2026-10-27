// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.preview

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.budget.MeteredMediaSource
import `in`.onpy.lightview.engine.metadata.MetadataProcessor
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.testKept
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PreviewProcessorTest {
    private val catalog = TestCatalog()
    private val kept = testKept()
    private val source = FakeMediaSource()
    private val dir: File = Files.createTempDirectory("previews").toFile()
    private val files = PreviewFiles(File(dir, "masters"), File(dir, "thumbs"))
    private val codec = FakeCodec()

    private fun processor(on: TestCatalog = catalog, thumbVersion: Long = Previews.THUMB_VERSION) =
        PreviewProcessor(on.db, kept, files, codec, thumbVersion = thumbVersion)

    private suspend fun scan(on: TestCatalog = catalog) = Scanner(on.db).scan(on.sourceId, source)

    private fun budgetOn(day: String, limit: Long) =
        DownloadBudget(catalog.db, limit, Clock.fixed(Instant.parse("${day}T12:00:00Z"), ZoneOffset.UTC))

    @Test
    fun `a thumbnail version bump rebuilds from masters without reading originals`() =
        runTest {
            repeat(3) { source.put("p$it.jpg") }
            scan()
            processor().fetchMasters(catalog.sourceId, source, budget = null)
            val opens = source.opens

            val report = processor(thumbVersion = Previews.THUMB_VERSION + 1).deriveThumbnails(catalog.sourceId)

            assertEquals(3, report.fromMasters)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `a rebuilt catalog finds kept masters without reading originals`() =
        runTest {
            source.put("p.jpg")
            scan()
            processor().fetchMasters(catalog.sourceId, source, budget = null)
            val opens = source.opens

            val rebuilt = TestCatalog()
            scan(rebuilt)
            val report = processor(rebuilt).fetchMasters(rebuilt.sourceId, source, budget = null)

            assertEquals(1, report.alreadyKept)
            assertEquals(opens, source.opens)
        }

    @Test
    fun `the budget stops the backfill and the next day resumes it`() =
        runTest {
            repeat(3) { source.put("p$it.jpg", size = 1_000) }
            scan()

            val day1 = budgetOn("2025-08-01", limit = 1_500)
            val first = processor().fetchMasters(catalog.sourceId, MeteredMediaSource(source, day1), day1)
            val day2 = budgetOn("2025-08-02", limit = 1_500)
            val second = processor().fetchMasters(catalog.sourceId, MeteredMediaSource(source, day2), day2)

            assertEquals(StopReason.BudgetSpent, first.stop)
            assertEquals(2, first.kept)
            assertEquals(StopReason.Done, second.stop)
            assertEquals(1, second.kept)
        }

    @Test
    fun `a dropped connection leaves the item pending with nothing kept`() =
        runTest {
            source.put("p.jpg")
            scan()
            source.failingReads["p.jpg"] = SourceError.Offline

            val failed = processor().fetchMasters(catalog.sourceId, source, budget = null)
            source.failingReads.clear()
            val retried = processor().fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(StopReason.SourceUnavailable(SourceError.Offline), failed.stop)
            assertEquals(0, failed.kept)
            assertEquals(1, retried.kept)
        }

    @Test
    fun `a file that cannot be read is tried once per pass while the rest continue`() =
        runTest {
            source.put("good1.jpg")
            source.put("good2.jpg")
            source.put("bad.jpg", modifiedAt = Instant.parse("2025-01-01T00:00:00Z")) // newest: tried first
            scan()
            source.failingReads["bad.jpg"] = SourceError.ReadFailed

            val report = processor().fetchMasters(catalog.sourceId, source, budget = null)

            assertEquals(StopReason.Done, report.stop)
            assertEquals(2, report.kept)
            assertEquals(1, report.skipped)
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

    /** Reads the whole original (as a decoder would) and returns a small fake image. */
    private class FakeCodec : PreviewCodec {
        val embeddedInputs = mutableListOf<ByteArray>()

        override fun master(file: SourceFile, kind: MediaKind): MasterResult {
            val buffer = ByteBuffer.allocate(file.size.toInt())
            try {
                while (buffer.hasRemaining() && file.read(buffer.position().toLong(), buffer) > 0) Unit
            } catch (e: SourceException) {
                return MasterResult.SourceFailed(e.error)
            }
            return MasterResult.Encoded(EncodedImage(ByteArray(100), 1440, 1080))
        }

        override fun thumbnail(input: ThumbnailInput): ThumbnailResult {
            if (input is ThumbnailInput.Embedded) embeddedInputs += input.bytes
            return ThumbnailResult.Encoded(EncodedImage(ByteArray(10), 320, 240), ByteArray(25))
        }
    }
}
