// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobWorkItem
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.work.FollowNetwork
import `in`.onpy.lightview.engine.work.FollowUp
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.Next
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every run queued here is an hour off, but sync's own, which finds no engine in the test's process. */
@RunWith(AndroidJUnit4::class)
class ScheduleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val schedule = Schedule(context)
    private val hour = Duration.ofHours(1)

    @Before
    fun quiet() = cancelAll()

    @After
    fun cancel() = cancelAll()

    private fun cancelAll() {
        scheduler.allPendingJobs.forEach { scheduler.cancel(it.id) }
        val slots = JobIds.followUp(run(hour))
        slots.running.clear()
    }

    private fun run(delay: Duration, charging: Boolean = false) = FollowUp(FollowNetwork.Connected, charging, delay)

    private fun queue(vararg runs: FollowUp) = schedule.after(Next.FollowUps(runs.toList()))

    private fun waiting(): List<JobInfo> = scheduler.allPendingJobs

    @Test
    fun aFollowUpSurvivesARebootAndIsHeldLittle() {
        queue(run(hour))

        val job = waiting().single()
        assertTrue(job.isPersisted)
        assertEquals(JobInfo.PRIORITY_HIGH, job.priority)
    }

    @Test
    fun aRunWaitingLongerNeverPushesBackTheSoonerOne() {
        queue(run(hour))
        queue(run(hour.multipliedBy(2)))

        assertEquals(hour.toMillis(), waiting().single().minLatencyMillis)
    }

    @Test
    fun aRunWantedNowReplacesOneLongPastDue() {
        val slots = JobIds.followUp(run(hour, charging = true))

        fun queueDue(due: Instant) =
            slots.queue(scheduler, due) { id, extras ->
                JobInfo
                    .Builder(id, ComponentName(context, WorkJobService::class.java))
                    .setRequiresCharging(true)
                    .setMinimumLatency(hour.toMillis())
                    .setExtras(extras.apply { putBoolean("later", due > Instant.now().minusSeconds(60)) })
                    .build()
            }
        queueDue(Instant.now().minus(hour))
        queueDue(Instant.now())

        assertTrue(waiting().single().extras.getBoolean("later"))
    }

    @Test
    fun aRunQueuedDuringOneUnderTheSameConstraintsLeavesItRunning() {
        val slots = JobIds.followUp(run(hour))
        slots.running.add(slots.ids.first())

        queue(run(hour))

        assertEquals(slots.ids.last(), waiting().single().id)
    }

    @Test
    fun aRunForTheChargerHoldsBackNoOther() {
        queue(run(hour, charging = true), run(hour))

        assertEquals(setOf(true, false), waiting().map { it.isRequireCharging }.toSet())
    }

    @Test
    fun theUsersOwnChangesGoOutInAnExpeditedJobBesideTheWaitingRun() {
        queue(run(hour), FollowUp(FollowNetwork.Connected, charging = false, Duration.ZERO, soon = true))

        assertEquals(listOf(true, false), waiting().sortedBy { it.id }.map { it.isExpedited })
    }

    @Test
    fun workGoesOutInARegularJobOnceTheExpeditedQuotaIsUsedUp() {
        val spent = OutOfExpeditedQuota(context)
        val soon = FollowUp(FollowNetwork.Connected, charging = false, Duration.ZERO, soon = true)

        Schedule(spent).after(Next.FollowUps(listOf(soon)))
        TransferJobs.scheduleExpedited(spent, JobIds.MODELS, ModelDownloadJobService::class.java)

        assertEquals(setOf(JobIds.SOON.ids.first(), JobIds.MODELS), spent.queued.map { it.id }.toSet())
    }

    @Test
    fun followingTheSettingsAgainKeepsThePeriodicRunsPeriod() {
        val counted = CountedSchedules(context)
        Schedule(counted).followSettings(emptySet())
        assertEquals(setOf(JobIds.PERIODIC, JobIds.CHARGER), waiting().map { it.id }.toSet())
        counted.scheduled.clear()

        Schedule(counted).followSettings(emptySet())
        assertEquals(emptyList(), counted.scheduled)

        Schedule(counted).followSettings(setOf(MobileData.Previews))
        assertEquals(listOf(JobIds.CHARGER), counted.scheduled)
    }
}

/** The system's own scheduler, as it changes what a waiting job says of itself. */
private class CountedSchedules(context: Context) : ContextWrapper(context) {
    private val system = context.getSystemService(JobScheduler::class.java)

    val scheduled = mutableListOf<Int>()

    private val scheduler =
        object : JobScheduler() {
            override fun schedule(job: JobInfo): Int = system.schedule(job).also { scheduled += job.id }

            override fun enqueue(job: JobInfo, work: JobWorkItem) = system.enqueue(job, work)

            override fun cancel(jobId: Int) = system.cancel(jobId)

            override fun cancelAll() = system.cancelAll()

            override fun getAllPendingJobs(): List<JobInfo> = system.allPendingJobs

            override fun getPendingJob(jobId: Int): JobInfo? = system.getPendingJob(jobId)

            override fun forNamespace(namespace: String): JobScheduler = system.forNamespace(namespace)
        }

    override fun getSystemService(name: String): Any? =
        if (name == JOB_SCHEDULER_SERVICE) scheduler else super.getSystemService(name)
}

/** Refuses expedited jobs as Android does, and only records the others, so none starts. */
private class OutOfExpeditedQuota(context: Context) : ContextWrapper(context) {
    private val scheduler =
        object : JobScheduler() {
            override fun schedule(job: JobInfo): Int {
                if (job.isExpedited) return RESULT_FAILURE
                queued += job
                return RESULT_SUCCESS
            }

            override fun enqueue(job: JobInfo, work: JobWorkItem) = RESULT_FAILURE

            override fun cancel(jobId: Int) = Unit

            override fun cancelAll() = Unit

            override fun getAllPendingJobs(): List<JobInfo> = queued

            override fun getPendingJob(jobId: Int): JobInfo? = queued.find { it.id == jobId }
        }

    val queued = mutableListOf<JobInfo>()

    override fun getSystemService(name: String): Any? =
        if (name == JOB_SCHEDULER_SERVICE) scheduler else super.getSystemService(name)
}
