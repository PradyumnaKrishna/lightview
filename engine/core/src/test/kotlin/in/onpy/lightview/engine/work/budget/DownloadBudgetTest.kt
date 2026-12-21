// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work.budget
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DownloadBudgetTest {
    private val catalog = TestCatalog()
    private val source =
        FakeMediaSource().apply {
            put("a.jpg", size = 600)
            put("b.jpg", size = 600)
        }

    private fun budgetAt(instant: String = "2025-03-01T12:00:00Z") =
        DownloadBudget(
            catalog.db,
            dailyLimitBytes = 1_000,
            clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC),
            zone = ZoneId.of("Asia/Kolkata"),
        )

    private fun readFully(source: MeteredMediaSource, locator: String) = readFully(source.open(locator))

    private fun readFully(file: SourceFile) =
        file.use {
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
    fun `user reads count against the local day, unlimited, and the budget resets the next day`() {
        // 18:00 UTC is 23:30 in Kolkata; 19:00 UTC is already the next local day.
        val evening = budgetAt("2025-03-01T18:00:00Z")
        val metered = MeteredMediaSource(source, evening)

        readFully(metered, "a.jpg")
        readFully(metered, "b.jpg")

        assertEquals(1_200, evening.usedToday())
        assertEquals(0, evening.roomToday())
        assertEquals(1_000, budgetAt("2025-03-01T19:00:00Z").roomToday())
    }

    @Test
    fun `two reads in progress cannot together exceed the limit`() {
        val budget = budgetAt()

        assertNotNull(budget.reserve(600))
        assertNull(budget.reserve(600))
    }

    @Test
    fun `usage is saved once no read is in progress, so the next process counts it`() {
        val clock = Clock.fixed(Instant.parse("2025-03-01T12:00:00Z"), ZoneOffset.UTC)
        val budget = DownloadBudget(catalog.db, 1_000_000, clock)
        val first = budget.reserve(300)!!
        val second = budget.reserve(300)!!
        readFully(first.meter(source.open("a.jpg")))
        first.settle()
        // A process starting now (a budget over the same catalog) need not see that yet.
        readFully(second.meter(source.open("a.jpg")))
        second.settle()

        assertEquals(1_200, budget.usedToday())
        assertEquals(budget.usedToday(), DownloadBudget(catalog.db, 1_000_000, clock).usedToday())
    }

    @Test
    fun `with no limit set, nothing is refused however much was used`() {
        val budget = DownloadBudget(catalog.db, dailyLimitBytes = null)
        budget.record(Long.MAX_VALUE / 2)

        assertNotNull(budget.reserve(Long.MAX_VALUE / 2))
    }

    // Each read receives a whole 1 kB block, as crypt does, however little it asks for.
    private val blocky =
        object : MediaSource by source {
            override fun open(locator: String, pattern: ReadPattern): SourceFile {
                val file = source.open(locator, pattern)
                return object : SourceFile by file {
                    override var bytesReceived: Long? = 0L

                    override fun read(position: Long, dst: ByteBuffer): Int =
                        file.read(position, dst).also { if (it > 0) bytesReceived = bytesReceived!! + 1_000 }
                }
            }
        }

    @Test
    fun `a source that counts bytes received is metered by them, not by bytes read`() {
        val budget = budgetAt("2025-03-01T12:00:00Z")

        readFully(MeteredMediaSource(blocky, budget), "a.jpg")

        assertEquals(3_000, budget.usedToday())
    }

    @Test
    fun `a background read is charged the bytes received too`() {
        val budget =
            DownloadBudget(
                catalog.db,
                dailyLimitBytes = 1_000_000,
                clock = Clock.fixed(Instant.parse("2025-03-01T12:00:00Z"), ZoneOffset.UTC),
            )
        val reservation = budget.reserve(100)!!

        readFully(reservation.meter(blocky.open("a.jpg")))
        reservation.settle()

        assertEquals(3_000, budget.usedToday())
    }

    @Test
    fun `the limit resets at the next midnight in the zone of the day`() {
        // 22:00 UTC is 03:30 the next day in Kolkata.
        val budget = budgetAt("2025-03-01T22:00:00Z")

        assertEquals(Instant.parse("2025-03-02T18:30:00Z"), budget.resetsAt())
    }
}
