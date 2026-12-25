// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.media.tags.testJpeg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class TimelineTest {
    private val pipeline = PipelineHarness()
    private val timeline = Timeline(pipeline.catalog.db, pipeline.files)
    private val july14 = LocalDate.parse("2025-07-14")
    private val july15 = LocalDate.parse("2025-07-15")

    private suspend fun signatures() = timeline.days().associate { it.day to it.signature }

    @Test
    fun `a day's signature moves when its tiles change, and the change feed reports it`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.source.put("b.jpg", testJpeg("2025:07:15 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            val changes = timeline.changes(Duration.ofMillis(10)).flowOn(Dispatchers.Default).produceIn(this)
            withTimeout(5_000) { changes.receive() } // the first emission: fetch now

            val unthumbed = signatures()
            pipeline.deriveThumbnails()
            val thumbed = signatures()
            assertNotEquals(unthumbed[july14], thumbed[july14])

            val id = pipeline.catalog.assetAt("a.jpg")!!.id
            val fingerprint =
                pipeline.catalog.db.assetMetadataQueries
                    .fingerprintsOf(listOf(id))
                    .executeAsOne()
                    .fingerprint!!
            pipeline.choices.marks.mark(setOf(Fingerprint(fingerprint)), Mark.Favorite, on = true)
            val marked = signatures()
            assertNotEquals(thumbed[july14], marked[july14])
            assertEquals(thumbed[july15], marked[july15])

            withTimeout(5_000) { changes.receive() }
            changes.cancel()
        }

    private suspend fun add(name: String) {
        pipeline.source.put(name, testJpeg("2025:07:15 10:00:00"))
        pipeline.list()
    }

    /** [changes] with a pace no test waits out. */
    private fun CoroutineScope.slowChanges() =
        timeline.changes(Duration.ofHours(1)).flowOn(Dispatchers.Default).produceIn(this)

    @Test
    fun `a photo added just after the grids opened shows without waiting`() =
        runBlocking {
            val changes = slowChanges()
            val opened = withTimeout(5_000) { changes.receive() }

            add("a.jpg")

            assertNotEquals(opened, withTimeout(5_000) { changes.receive() })
            changes.cancel()
        }

    @Test
    fun `what the user looks for cuts the wait short, but not twice in a row`() =
        runBlocking {
            val changes = slowChanges()
            withTimeout(5_000) { changes.receive() }
            add("a.jpg")
            withTimeout(5_000) { changes.receive() }

            add("b.jpg")
            assertNull(withTimeoutOrNull(500) { changes.receive() })
            timeline.showNow()
            withTimeout(5_000) { changes.receive() }

            add("c.jpg")
            timeline.showNow()
            assertNull(withTimeoutOrNull(500) { changes.receive() })
            changes.cancel()
        }

    private fun fingerprintOf(locator: String) =
        Fingerprint(
            pipeline.catalog.db.assetMetadataQueries
                .fingerprintsOf(listOf(pipeline.catalog.assetAt(locator)!!.id))
                .executeAsOne()
                .fingerprint!!,
        )

    @Test
    fun `the newest days are the timeline's first days, whole, back to the item asked for`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:13 10:00:00"))
            pipeline.source.put("b.jpg", testJpeg("2025:07:14 09:00:00"))
            pipeline.source.put("c.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.source.put("d.jpg", testJpeg("2025:07:15 10:00:00"))
            pipeline.list()
            pipeline.readDetails()

            val all = timeline.days()
            assertEquals(all.take(2), timeline.newestDays(2))
            assertEquals(all, timeline.newestDays(10))
        }

    @Test
    fun `a rename moves no day's signature, since no tile shows a name`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            val before = signatures()

            val file =
                pipeline.catalog.db.sourceObjectQueries
                    .knownForSource(pipeline.catalog.sourceId)
                    .executeAsOne()
            pipeline.catalog.db.sourceObjectQueries
                .markSeen("renamed.jpg", file.parent_path, scan = 0, id = file.id)

            assertEquals(before, signatures())
        }

    @Test
    fun `a photo turned a quarter by its orientation shows as tall as it is wide`() {
        val tile =
            TimelineItem(
                id = "a",
                isVideo = false,
                localDateTime = july14.atStartOfDay(),
                name = "a.jpg",
                durationMs = null,
                width = 4000,
                height = 3000,
                orientation = 6,
                isMotionPhoto = false,
                isLivePhoto = false,
                thumbnailPath = null,
                isFavorite = false,
                markable = true,
            )

        assertEquals(3000L to 4000L, tile.shownWidth to tile.shownHeight)
    }

    @Test
    fun `an archived photo shows only on the Archive page`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.source.put("b.jpg", testJpeg("2025:07:15 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            pipeline.choices.marks.mark(setOf(fingerprintOf("b.jpg")), Mark.Archived, on = true)

            assertEquals(listOf("a.jpg"), timeline.items(ItemQuery.Timeline).map { it.name })
            assertEquals(1, timeline.count(ItemQuery.Folder(pipeline.catalog.sourceId, "")))
            assertEquals(listOf("b.jpg"), timeline.items(ItemQuery.Archived).map { it.name })
        }
}
