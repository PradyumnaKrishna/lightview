// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.budget

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import java.nio.ByteBuffer
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadBudgetTest {
    private val catalog = TestCatalog()
    private val source =
        FakeMediaSource().apply {
            put("a.jpg", size = 600)
            put("b.jpg", size = 600)
        }

    private fun budgetAt(instant: String) =
        DownloadBudget(
            catalog.db,
            dailyLimitBytes = 1_000,
            clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC),
            zone = ZoneId.of("Asia/Kolkata"),
        )

    private fun readFully(source: MeteredMediaSource, locator: String) =
        source.open(locator).use { file ->
            val buffer = ByteBuffer.allocate(256)
            var position = 0L
            while (true) {
                buffer.clear()
                val n = file.read(position, buffer)
                if (n < 0) break
                position += n
            }
        }

    @Test
    fun `reads count against the local day and the budget resets the next day`() {
        // 18:00 UTC is 23:30 in Kolkata; 19:00 UTC is already the next local day.
        val evening = budgetAt("2025-03-01T18:00:00Z")
        val metered = MeteredMediaSource(source, evening, flushEveryBytes = 100)

        readFully(metered, "a.jpg")
        assertTrue(evening.hasRoomForAnotherItem())
        readFully(metered, "b.jpg")

        assertEquals(1_200, evening.usedToday())
        assertFalse(evening.hasRoomForAnotherItem())
        assertTrue(budgetAt("2025-03-01T19:00:00Z").hasRoomForAnotherItem())
    }
}
