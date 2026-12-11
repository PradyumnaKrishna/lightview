// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.metadata.testJpeg
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.testKept
import `in`.onpy.lightview.engine.testUser
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ChoicesTest {
    @Test
    fun `only an item leaving the archive asks for its kept data back`() =
        runTest {
            val catalog = TestCatalog()
            val userData = catalog.userData(testUser())
            val source = FakeMediaSource().apply { put("a.jpg", testJpeg("2025:07:14 18:32:10")) }
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, testKept(), userData)
            var unarchived = 0
            val choices = Choices(catalog.db, userData, unarchived = { unarchived++ })
            val id = listOf(catalog.assetAt("a.jpg")!!.id)

            choices.setMark(id, Mark.Favorite, on = true)
            choices.setMark(id, Mark.Hidden, on = true)
            choices.setMark(id, Mark.Archived, on = true)
            assertEquals(0, unarchived)

            choices.setMark(id, Mark.Archived, on = false)
            choices.setMark(id, Mark.Archived, on = false)
            assertEquals(1, unarchived)
        }
}
