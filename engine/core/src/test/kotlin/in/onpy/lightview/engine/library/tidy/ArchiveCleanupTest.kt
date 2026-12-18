// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.tidy
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.media.tags.testJpeg
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArchiveCleanupTest {
    private val pipeline = PipelineHarness()

    private fun fingerprintOf(locator: String) =
        Fingerprint(
            pipeline.catalog.db.assetMetadataQueries
                .fingerprintsOf(listOf(pipeline.catalog.assetAt(locator)!!.id))
                .executeAsOne()
                .fingerprint!!,
        )

    private fun archive(locator: String, on: Boolean = true) =
        pipeline.choices.mark(setOf(fingerprintOf(locator)), Mark.Archived, on)

    @Test
    fun `30 days after archiving, the preview leaves and the tile and mark stay`() =
        runBlocking<Unit> {
            pipeline.indexed("a.jpg", "b.jpg")
            val key = pipeline.contentKey("a.jpg")
            archive("a.jpg")
            pipeline.clock.advance(Maintenance.ARCHIVED_FOR.minusDays(1))
            pipeline.maintenance().settleArchive()
            assertNotNull(pipeline.kept.master(key))

            pipeline.clock.advance(Maintenance.ARCHIVED_FOR)
            pipeline.maintenance().settleArchive()

            assertNull(pipeline.kept.master(key))
            val tile =
                pipeline.catalog.db.previewQueries
                    .thumbnailsOf(listOf(key))
                    .executeAsOne()
            assertTrue(pipeline.files.thumbnail(key, tile.thumb_tier!!, tile.thumb_version!!).isFile)
            assertEquals(
                setOf(fingerprintOf("a.jpg")),
                pipeline.choices.marked(setOf(fingerprintOf("a.jpg")), Mark.Archived),
            )
            assertNotNull(pipeline.kept.master(pipeline.contentKey("b.jpg")))
        }

    @Test
    fun `a cleaned-up item gets its tile back from kept data on a rebuilt catalog`() =
        runBlocking<Unit> {
            pipeline.source.put("a.jpg", testJpeg("2025:07:10 10:00:00", thumbnail = ByteArray(3_000) { 7 }))
            pipeline.list()
            pipeline.readDetails()
            pipeline.fetchPreviews()
            pipeline.deriveThumbnails()
            archive("a.jpg")
            pipeline.clock.advance(Maintenance.ARCHIVED_FOR.plusDays(1))
            pipeline.maintenance().settleArchive()

            val rebuilt = pipeline.rebuilt()
            rebuilt.list()
            rebuilt.readDetails()

            assertEquals(1, rebuilt.deriveThumbnails().fromEmbedded)
        }

    @Test
    fun `unarchiving after the clean-up downloads the preview again`() =
        runBlocking<Unit> {
            pipeline.indexed("a.jpg")
            val key = pipeline.contentKey("a.jpg")
            archive("a.jpg")
            pipeline.clock.advance(Maintenance.ARCHIVED_FOR.plusDays(1))
            pipeline.maintenance().settleArchive()
            assertFalse(pipeline.maintenance().anyUnarchived())

            archive("a.jpg", on = false)
            assertTrue(pipeline.maintenance().anyUnarchived())
            pipeline.maintenance().settleArchive()
            // Outside any preview window: only a fetch asked for brings it.
            pipeline.fetchPreviews(since = Long.MAX_VALUE)

            assertNotNull(pipeline.kept.master(key))
        }

    @Test
    fun `content a present file not read yet may hold stays`() =
        runBlocking<Unit> {
            val bytes = testJpeg("2025:07:10 10:00:00")
            pipeline.source.put("a.jpg", bytes)
            pipeline.list()
            pipeline.readDetails()
            pipeline.fetchPreviews()
            pipeline.deriveThumbnails()
            archive("a.jpg")
            pipeline.source.put("copy/a.jpg", bytes)
            pipeline.list()
            pipeline.clock.advance(Maintenance.ARCHIVED_FOR.plusDays(1))

            pipeline.maintenance().settleArchive()

            assertNotNull(pipeline.kept.master(pipeline.contentKey("a.jpg")))
        }

    @Test
    fun `rederiving a cleaned-up item keeps its tile`() =
        runBlocking<Unit> {
            pipeline.indexed("a.jpg")
            val key = pipeline.contentKey("a.jpg")
            archive("a.jpg")
            pipeline.clock.advance(Maintenance.ARCHIVED_FOR.plusDays(1))
            pipeline.maintenance().settleArchive()

            pipeline.maintenance().run(
                setOf(pipeline.catalog.assetAt("a.jpg")!!.id),
                setOf(RepairKind.Rederive),
            )
            pipeline.deriveThumbnails()

            val tile =
                pipeline.catalog.db.previewQueries
                    .thumbnailsOf(listOf(key))
                    .executeAsOne()
            assertTrue(pipeline.files.thumbnail(key, tile.thumb_tier!!, tile.thumb_version!!).isFile)
        }

    @Test
    fun `a clean-up cut short after the catalog took its preview finishes on the next`() =
        runBlocking<Unit> {
            pipeline.indexed("a.jpg")
            val key = pipeline.contentKey("a.jpg")
            archive("a.jpg")
            pipeline.clock.advance(Maintenance.ARCHIVED_FOR.plusDays(1))
            pipeline.catalog.db.previewQueries
                .cleanArchived(listOf(key))

            pipeline.maintenance().settleArchive()

            assertNull(pipeline.kept.master(key))
            assertFalse(pipeline.files.master(key).exists())
        }
}
