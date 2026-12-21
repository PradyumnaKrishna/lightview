// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.NoFaceImages
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.smart.FaceImages
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class RegroupTest {
    @Test
    fun `faces changing every 10 s with the app in front regroup at most once a minute, at once when a run settles`() =
        runTest {
            val saved = MutableStateFlow(Analysis.Saved(0, settled = false))
            val regrouped = regroupsWhileFacesChange(inFront = true, saved, changes = 18)
            val paced = regrouped.at.toList()
            saved.value = Analysis.Saved(1, settled = true)
            runCurrent()

            assertSpaced(paced, 1.minutes)
            assertEquals(testScheduler.currentTime, regrouped.at.last())
        }

    @Test
    fun `faces changing every 10 s away from the app regroup at most once in five minutes`() =
        runTest { assertSpaced(regroupsWhileFacesChange(inFront = false, changes = 66).at, 5.minutes) }

    private suspend fun TestScope.regroupsWhileFacesChange(
        inFront: Boolean,
        saved: Flow<Analysis.Saved> = MutableStateFlow(Analysis.Saved(0, settled = false)),
        changes: Int,
    ): Regrouped {
        val h = PipelineHarness()
        val regrouped = Regrouped { testScheduler.currentTime }
        People(h.store, h.catalog.db, h.choices.people, fakePlans(), regrouped)
            .start(
                FakeWorkRequests(inFront),
                testScheduler.timeSource,
                saved,
                backgroundScope,
                StandardTestDispatcher(testScheduler),
            )
        repeat(changes) {
            delay(10.seconds)
            // Forgetting faces moves the store's facesChanges, as analysis adding faces does.
            h.store.forget(AnalysisKind.Faces)
        }
        return regrouped
    }

    private fun assertSpaced(at: List<Long>, gap: Duration) {
        val gaps = at.zipWithNext { a, b -> b - a }
        assertTrue(gaps.isNotEmpty() && gaps.all { it >= gap.inWholeMilliseconds }, "regrouped at $at")
    }

    // People prunes the crops after each regroup that wrote groups, so the calls count those regroups.
    private class Regrouped(private val now: () -> Long) : FaceImages by NoFaceImages {
        val at = mutableListOf<Long>()

        override fun prune(faces: Collection<String>) {
            at += now()
        }
    }
}
