// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.tidy
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.choices.folderKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.source.PhoneAccess
import kotlinx.coroutines.runBlocking
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GoneDeletionTest {
    private val pipeline = PipelineHarness()

    private suspend fun gone() = pipeline.issues().gone().files

    @Test
    fun `deleting a gone file frees its kept data and keeps the user's choices`() =
        runBlocking<Unit> {
            pipeline.indexed("a.jpg", "b.jpg", "c.jpg")
            val key = pipeline.contentKey("a.jpg")
            val choices = pipeline.catalog.choices(pipeline.user)
            val fingerprint = fingerprintOf("a.jpg")
            choices.marks.mark(setOf(fingerprint), Mark.Favorite, on = true)
            pipeline.source.remove("a.jpg")
            pipeline.list()

            val outcome = pipeline.retention().deleteGone(gone().map { it.id }.toSet())

            assertEquals(GoneDeletion.Deleted(1), outcome)
            assertEquals(emptyList(), gone())
            assertNull(pipeline.kept.master(key))
            assertFalse(pipeline.files.master(key).isFile)
            assertNotNull(pipeline.kept.master(pipeline.contentKey("b.jpg")))
            assertEquals(setOf(fingerprint), choices.marks.marked(setOf(fingerprint), Mark.Favorite))
        }

    @Test
    fun `gone files are not deleted while a walk runs`() =
        runBlocking {
            pipeline.indexed("a.jpg", "b.jpg", "c.jpg")
            pipeline.source.remove("a.jpg")
            pipeline.list()
            val ids = gone().map { it.id }.toSet()
            // A walk stopped before its first folder: it stays running.
            Scanner(pipeline.catalog.db, pipeline.clock).scan(pipeline.catalog.sourceId, pipeline.source) { false }

            assertEquals(GoneDeletion.WalkRunning, pipeline.retention().deleteGone(ids))
            assertEquals(1, gone().size)
        }

    @Test
    fun `files gone 30 days are deleted on their own, and only those`() =
        runBlocking {
            pipeline.indexed("a.jpg", "b.jpg", "c.jpg")
            pipeline.source.remove("a.jpg")
            pipeline.list()
            pipeline.clock.advance(Duration.ofDays(20))
            pipeline.source.remove("b.jpg")
            pipeline.list()
            pipeline.clock.advance(Retention.GONE_FOR.minusDays(20))

            assertEquals(1, pipeline.retention().deleteLongGone(FakePhoneMedia()))
            assertEquals(listOf("b.jpg"), gone().map { it.name })
        }

    @Test
    fun `a gone file's kept data stays while a folder of the library is hidden here`() =
        runBlocking<Unit> {
            pipeline.indexed("a.jpg", "b.jpg")
            val key = pipeline.contentKey("a.jpg")
            // Another folder of the library, not shown here: a copy of a.jpg may sit there.
            val choices = pipeline.catalog.choices(pipeline.user)
            choices.folders.addFolder("drive", "other", "Other")
            choices.folders.removeFolder(folderKey("drive", "other"), fromLibrary = false)
            pipeline.source.remove("a.jpg")
            pipeline.list()
            pipeline.clock.advance(Retention.GONE_FOR.plusDays(1))

            pipeline.retention().deleteLongGone(FakePhoneMedia())

            assertNotNull(pipeline.kept.master(key))
        }

    @Test
    fun `a file deleted on its own keeps the data a present copy shares`() =
        runBlocking<Unit> {
            val bytes = testJpeg("2025:07:10 10:00:00")
            pipeline.source.put("a.jpg", bytes)
            pipeline.list()
            pipeline.readDetails()
            pipeline.fetchPreviews()
            // A copy read later finds the content's kept data, under the first file's key.
            pipeline.source.put("copy/a.jpg", bytes)
            pipeline.list()
            pipeline.readDetails()
            pipeline.source.remove("a.jpg")
            pipeline.list()
            pipeline.clock.advance(Retention.GONE_FOR)

            assertEquals(1, pipeline.retention().deleteLongGone(FakePhoneMedia()))
            assertNotNull(pipeline.kept.master(pipeline.contentKey("copy/a.jpg")))
        }

    @Test
    fun `a phone file still in Android's trash outlives 30 days`() =
        runBlocking {
            val media = FakePhoneMedia()
            val (phoneId, _) = pipeline.onPhone(media)
            val id = media.ids().single()
            val db = pipeline.catalog.db
            db.sourceObjectQueries.markTrashed(
                pipeline.clock.millis(),
                listOf(
                    db.sourceObjectQueries
                        .knownAt(phoneId, id.toString())
                        .executeAsOne()
                        .id,
                ),
            )
            media.inTrash = mapOf(id to Instant.EPOCH)
            pipeline.clock.advance(Retention.GONE_FOR.plusDays(1))

            assertEquals(0, pipeline.retention().deleteLongGone(media))
            media.inTrash = null
            assertEquals(0, pipeline.retention().deleteLongGone(media))

            media.inTrash = emptyMap()
            media.access = PhoneAccess.None
            assertEquals(0, pipeline.retention().deleteLongGone(media))
            media.access = PhoneAccess.Full
            assertEquals(1, pipeline.retention().deleteLongGone(media))
        }

    private fun fingerprintOf(locator: String) =
        Fingerprint(
            pipeline.catalog.db.assetMetadataQueries
                .fingerprintsOf(listOf(pipeline.catalog.assetAt(locator)!!.id))
                .executeAsOne()
                .fingerprint!!,
        )
}
