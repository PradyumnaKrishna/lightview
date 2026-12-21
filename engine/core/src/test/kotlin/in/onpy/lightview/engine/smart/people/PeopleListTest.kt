// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.browse.timeline.Timeline
import `in`.onpy.lightview.engine.catalog.db.People_face
import `in`.onpy.lightview.engine.catalog.db.People_person
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.media.tags.testJpeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds

class PeopleListTest {
    private val pipeline = PipelineHarness()

    @Test
    fun `people's changes skip thumbnails and wake on the people mirror`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            val changes =
                pipeline.people
                    .shown(10.milliseconds)
                    .flowOn(Dispatchers.Default)
                    .produceIn(this)
            withTimeout(5_000) { changes.receive() }

            pipeline.deriveThumbnails()
            val afterThumbnails = withTimeoutOrNull(300) { changes.receive() }
            pipeline.catalog.db.peopleQueries
                .putPerson(People_person("asha", "Asha", 0, null))

            assertNull(afterThumbnails)
            withTimeout(5_000) { changes.receive() }
            changes.cancel()
        }

    @Test
    fun `a hidden or archived photo counts for no one in People, and leaves the person's photos`() =
        runBlocking {
            listOf("a", "b", "c").forEachIndexed { hour, name ->
                pipeline.source.put("$name.jpg", testJpeg("2025:07:14 1$hour:00:00"))
            }
            pipeline.list()
            pipeline.readDetails()
            val fingerprints =
                listOf("a", "b", "c").associateWith { name ->
                    val id = pipeline.catalog.assetAt("$name.jpg")!!.id
                    pipeline.catalog.db.assetMetadataQueries
                        .fingerprintsOf(listOf(id))
                        .executeAsOne()
                        .fingerprint!!
                }
            val people = pipeline.catalog.db.peopleQueries
            people.putPerson(People_person("asha", "Asha", 0, null))
            fingerprints.values.forEach { fp ->
                people.putFace(
                    People_face("$fp:100,100,300,300", fp, fp, 100, 100, 300, 300, 0.9, "asha", "grouped", null),
                )
            }
            val choices = pipeline.catalog.choices(pipeline.user)
            choices.marks.mark(setOf(Fingerprint(fingerprints.getValue("c"))), Mark.Hidden, on = true)
            choices.marks.mark(setOf(Fingerprint(fingerprints.getValue("b"))), Mark.Archived, on = true)

            assertEquals(1, pipeline.peopleList().single().photos)
            assertEquals(1, Timeline(pipeline.catalog.db, pipeline.files).count(ItemQuery.Person("asha")))
        }
}
