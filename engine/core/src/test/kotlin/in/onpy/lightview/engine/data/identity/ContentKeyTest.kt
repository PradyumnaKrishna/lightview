// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.identity

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.source.FakeMediaSource
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class ContentKeyTest {
    @Test
    fun `a file listed but not yet processed has the key ContentKey gives it`() =
        runTest {
            val catalog = TestCatalog()
            val modified = Instant.parse("2024-03-05T06:07:08Z")
            FakeMediaSource().apply { put("a|b.jpg", size = 1_234, modifiedAt = modified) }.let {
                Scanner(catalog.db).scan(catalog.sourceId, it)
            }
            val key =
                catalog.db.previewQueries
                    .contentOf(catalog.assetAt("a|b.jpg")!!.id)
                    .executeAsOne()
                    .content_key

            assertEquals(ContentKey.of("a|b.jpg", 1_234, modified.toEpochMilli()), key)
            assertEquals(1_234, ContentKey.sizeOf(key))
        }
}
