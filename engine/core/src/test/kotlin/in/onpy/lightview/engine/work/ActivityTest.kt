// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ActivityTest {
    @Test
    fun `changes push the latest state once per gap, not each read`() =
        runTest {
            val activity = Activity(Clock.systemUTC())
            val seen = mutableListOf<Activity.Snapshot>()
            val watching = launch { activity.changes(Duration.ofMillis(250)).toList(seen) }
            runCurrent()

            val work = activity.startRead("a", "a.jpg")
            repeat(10) { work.read(100) }
            advanceTimeBy(300)
            runCurrent()
            watching.cancel()

            assertEquals(listOf(0L, 1000L), seen.map { s -> s.inFlight.sumOf { it.bytesRead } })
        }

    @Test
    fun `a stage the app can't show is refused when it starts`() {
        assertFailsWith<IllegalArgumentException> { Activity(Clock.systemUTC()).start(StageId.Tidy, null, "tidy") }
    }
}
