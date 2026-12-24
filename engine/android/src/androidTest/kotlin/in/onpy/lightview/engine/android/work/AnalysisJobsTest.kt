// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobScheduler
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.android.work.AnalysisJobs
import `in`.onpy.lightview.engine.work.RunOutcome
import `in`.onpy.lightview.engine.work.StageId
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class AnalysisJobsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    // Unplugged, so no job queued here starts and counts as running; a job an earlier test class
    // queued may still run in this process, so it is stopped and waited for.
    @Before
    fun quiet() {
        shell("dumpsys battery unplug")
        JobIds.ANALYSIS.ids.forEach(scheduler::cancel)
        val until = System.nanoTime() + Duration.ofSeconds(30).toNanos()
        while (JobIds.ANALYSIS.running.isNotEmpty() && System.nanoTime() < until) Thread.sleep(50)
        check(JobIds.ANALYSIS.running.isEmpty()) { "An analysis job kept running" }
    }

    @After
    fun cancel() {
        JobIds.ANALYSIS.ids.forEach(scheduler::cancel)
        JobIds.ANALYSIS.running.clear()
        shell("dumpsys battery reset")
    }

    private fun shell(command: String) =
        InstrumentationRegistry
            .getInstrumentation()
            .uiAutomation
            .executeShellCommand(command)
            .close()

    @Test
    fun analysisLeftQueuesAPersistedJobOnTheCharger() {
        AnalysisJobs.after(context, RunOutcome.More(StageId.Analysis), charging = true, Instant.now())

        val job = assertNotNull(scheduler.getPendingJob(JobIds.ANALYSIS.ids.first()))
        assertTrue(job.isPersisted)
        assertTrue(job.isRequireCharging)
        assertEquals(0L, job.minLatencyMillis)
    }

    @Test
    fun aStartUnderWayIsNeverReplaced() {
        val now = Instant.now()
        val (first, second) = JobIds.ANALYSIS.ids
        AnalysisJobs.after(context, heldBack(now.plus(Duration.ofMinutes(10))), charging = true, now)
        JobIds.ANALYSIS.running.add(first)

        AnalysisJobs.after(context, RunOutcome.More(StageId.Analysis), charging = true, now)
        assertNull(scheduler.getPendingJob(second))

        AnalysisJobs.after(context, RunOutcome.More(StageId.Analysis), charging = true, now, finishing = first)
        assertEquals(Duration.ofMinutes(10).toMillis(), pendingLatency(first))
        assertEquals(0L, pendingLatency(second))
    }

    @Test
    fun aStartEndingNeverReplacesTheOtherIDsStart() {
        val now = Instant.now()
        val (first, second) = JobIds.ANALYSIS.ids
        JobIds.ANALYSIS.running.add(first)
        AnalysisJobs.after(context, heldBack(now.plus(Duration.ofMinutes(10))), charging = true, now, finishing = first)
        JobIds.ANALYSIS.running.clear()
        JobIds.ANALYSIS.running.add(second)

        AnalysisJobs.after(context, RunOutcome.More(StageId.Analysis), charging = true, now, finishing = first)

        assertEquals(Duration.ofMinutes(10).toMillis(), pendingLatency(second))
        assertNull(scheduler.getPendingJob(first))
    }

    @Test
    fun aWaitingJobDueSoonerStaysWhateverItsLatency() {
        val now = Instant.now()
        val due = now.plus(Duration.ofMinutes(10))
        AnalysisJobs.after(context, heldBack(due), charging = true, now.minus(Duration.ofMinutes(20)))

        AnalysisJobs.after(context, heldBack(due.plus(Duration.ofMinutes(5))), charging = true, now)

        assertEquals(Duration.ofMinutes(30).toMillis(), pendingLatency(JobIds.ANALYSIS.ids.first()))
    }

    private fun heldBack(until: Instant) = RunOutcome.WaitFor(emptyMap(), mapOf(StageId.Analysis to until))

    private fun pendingLatency(id: Int) = assertNotNull(scheduler.getPendingJob(id)).minLatencyMillis
}
