// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.job.JobScheduler
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.android.work.AnalysisJobs
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import `in`.onpy.lightview.engine.pipeline.StageId
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class AnalysisJobsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    @After
    fun cancel() = scheduler.cancel(AnalysisJobs.JOB_ID)

    @Test
    fun analysisLeftQueuesAPersistedJobOnTheCharger() {
        AnalysisJobs.after(context, RunOutcome.More(StageId.Analysis), charging = true, Instant.now())

        val job = assertNotNull(scheduler.getPendingJob(AnalysisJobs.JOB_ID))
        assertTrue(job.isPersisted)
        assertTrue(job.isRequireCharging)
        assertEquals(0L, job.minLatencyMillis)
    }
}
