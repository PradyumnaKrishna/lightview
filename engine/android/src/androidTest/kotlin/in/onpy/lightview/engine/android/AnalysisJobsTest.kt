// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.job.JobScheduler
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.android.work.AnalysisJobs
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import `in`.onpy.lightview.engine.pipeline.StageId
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class AnalysisJobsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    // Unplugged, so no job queued here starts and sets the running flag; a job an earlier test class
    // queued may still run in this process, so it is stopped and waited for.
    @Before
    fun quiet() {
        shell("dumpsys battery unplug")
        scheduler.cancel(AnalysisJobs.JOB_ID)
        val until = System.nanoTime() + Duration.ofSeconds(30).toNanos()
        while (AnalysisJobs.running.get() && System.nanoTime() < until) Thread.sleep(50)
        check(!AnalysisJobs.running.get()) { "An analysis job kept running" }
    }

    @After
    fun cancel() {
        scheduler.cancel(AnalysisJobs.JOB_ID)
        AnalysisJobs.running.set(false)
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

        val job = assertNotNull(scheduler.getPendingJob(AnalysisJobs.JOB_ID))
        assertTrue(job.isPersisted)
        assertTrue(job.isRequireCharging)
        assertEquals(0L, job.minLatencyMillis)
    }

    @Test
    fun onlyTheJobItselfReplacesARunningStart() {
        val now = Instant.now()
        AnalysisJobs.after(context, heldBack(now.plus(Duration.ofMinutes(10))), charging = true, now)
        AnalysisJobs.running.set(true)

        AnalysisJobs.after(context, RunOutcome.More(StageId.Analysis), charging = true, now)
        assertEquals(Duration.ofMinutes(10).toMillis(), pendingLatency())

        AnalysisJobs.after(context, RunOutcome.More(StageId.Analysis), charging = true, now, replace = true)
        assertEquals(0L, pendingLatency())
    }

    @Test
    fun aWaitingJobDueSoonerStaysWhateverItsLatency() {
        val now = Instant.now()
        val due = now.plus(Duration.ofMinutes(10))
        AnalysisJobs.after(context, heldBack(due), charging = true, now.minus(Duration.ofMinutes(20)))

        AnalysisJobs.after(context, heldBack(due.plus(Duration.ofMinutes(5))), charging = true, now)

        assertEquals(Duration.ofMinutes(30).toMillis(), pendingLatency())
    }

    private fun heldBack(until: Instant) = RunOutcome.WaitFor(emptyMap(), mapOf(StageId.Analysis to until))

    private fun pendingLatency() = assertNotNull(scheduler.getPendingJob(AnalysisJobs.JOB_ID)).minLatencyMillis
}
