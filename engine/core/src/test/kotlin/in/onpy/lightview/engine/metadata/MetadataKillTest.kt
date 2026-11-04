// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.PipelineHarness.Tuning
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.test.runTest
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Kill-at-every-commit for reading details: the process is killed every few file opens
 * (each following the previous file's commit) and restarted as the engine restarts,
 * closing interrupted attempts and counting a dead run's reservations as used. Wherever
 * the kills land, every file ends with the details an unkilled pass reads, none is set
 * aside, and the bandwidth the kills wasted is counted, not hidden.
 */
class MetadataKillTest {
    private val files = 12

    private class Outcome(val dates: Map<String, Long?>, val problems: Int, val usedBytes: Long, val opens: Int)

    private suspend fun run(killEvery: Int?): Outcome {
        val pipeline = PipelineHarness()
        val source = pipeline.source
        val catalog = pipeline.catalog
        val clock = pipeline.clock
        repeat(files) { source.put("IMG_$it.jpg", testJpeg("2025:07:${10 + it} 10:00:00")) }
        pipeline.list()
        val budget = DownloadBudget(catalog.db, 1_000_000_000, clock)
        val opensBefore = source.steps

        var restarts = 0
        while (true) {
            source.killAfter = killEvery
            try {
                if (pipeline.readDetails(budget = budget, tuning = Tuning(parallel = 1)).stop == StopReason.Done) break
            } catch (_: FakeMediaSource.SimulatedCrash) {
                if (++restarts > 200) fail("killed every $killEvery opens, reading never finished")
                // The engine opening again after the process died.
                WorkAttempts(catalog.db, clock).closeInterrupted()
                budget.closeInterrupted()
                // Past an interrupted file's first backoff, as the next pass would be.
                clock.advance(Duration.ofHours(1))
            }
        }
        val dates =
            (0 until files).associate { i ->
                val id = catalog.assetAt("IMG_$i.jpg")!!.id
                "IMG_$i.jpg" to
                    catalog.db.browseQueries
                        .details(id)
                        .executeAsOne()
                        .local_date_time
            }
        return Outcome(
            dates,
            catalog.db.workQueries
                .problems()
                .executeAsList()
                .size,
            budget.usedToday(),
            source.steps - opensBefore,
        )
    }

    @Test
    fun `reading details killed at any file ends as an unkilled pass`() =
        runTest {
            val reference = run(killEvery = null)
            for (every in 1..reference.opens) {
                val killed = run(killEvery = every)
                assertEquals(reference.dates, killed.dates, "killed every $every opens")
                assertEquals(0, killed.problems, "killed every $every opens")
                assertTrue(killed.usedBytes >= reference.usedBytes, "killed every $every opens: wasted bytes hidden")
            }
        }
}
