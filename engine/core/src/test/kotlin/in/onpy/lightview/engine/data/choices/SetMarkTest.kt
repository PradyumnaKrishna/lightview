// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.testKept
import `in`.onpy.lightview.engine.testUser
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SetMarkTest {
    @Test
    fun `only an item leaving the archive asks for its kept data back`() =
        runTest {
            val catalog = TestCatalog()
            val choices = catalog.choices(testUser())
            val source = FakeMediaSource().apply { put("a.jpg", testJpeg("2025:07:14 18:32:10")) }
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, testKept(), choices)
            val id = listOf(catalog.assetAt("a.jpg")!!.id)
            val unarchived =
                listOf(
                    Mark.Favorite to true,
                    Mark.Hidden to true,
                    Mark.Archived to true,
                    Mark.Archived to false,
                    Mark.Archived to false,
                ).map { (mark, on) -> choices.marks.setMark(id, mark, on).unarchived }

            assertEquals(listOf(false, false, false, true, false), unarchived)
        }
}
