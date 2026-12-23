// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.catalog.db.Asset_face
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.smart.people.PersonMoves
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import `in`.onpy.lightview.engine.catalog.db.Person as PersonRow

class PeopleFacesTest {
    private val pipeline = PipelineHarness()

    @Test
    fun `a small face is at the back unless it is named`() =
        runBlocking {
            pipeline.source.put("a.jpg", testJpeg("2025:07:14 10:00:00"))
            pipeline.list()
            pipeline.readDetails()
            val id = pipeline.catalog.assetAt("a.jpg")!!.id
            val fp =
                pipeline.catalog.db.assetMetadataQueries
                    .fingerprintsOf(listOf(id))
                    .executeAsOne()
                    .fingerprint!!
            val people = pipeline.catalog.db.peopleQueries
            people.putPerson(PersonRow("asha", "Asha", 0, null))

            // Its size is unknown, so its master counts as 1440 px square: 30 thousandths are 43 px, 20 are 29.
            fun face(x0: Long, side: Long, person: String?) {
                val (x1, y1) = x0 + side to 100 + side
                people.putFace(Asset_face("$fp:$x0,100,$x1,$y1", fp, fp, x0, 100, x1, y1, 0.9, person, null, null))
            }
            face(100, 30, null)
            face(400, 20, null)
            face(700, 20, "asha")

            assertEquals(
                listOf(false, true, false),
                PeopleFaces(pipeline.catalog.db, PersonMoves()).inItem(id).map { it.atBack },
            )
        }
}
