// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.os.PersistableBundle
import `in`.onpy.lightview.engine.work.FollowUp
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** Every job of the app by its ID. IDs outlive an update of the app, so none is ever given to another job. */
internal object JobIds {
    private const val BASE = 0x4c560000

    const val TRANSFER = BASE
    val ANALYSIS = JobSlots(BASE + 1, BASE + 2)
    const val PHONE = BASE + 3
    const val MODELS = BASE + 4
    const val PERIODIC = BASE + 5
    const val CHARGER = BASE + 6
    const val RESUME = BASE + 7
    const val NOW = BASE + 8
    val SOON = JobSlots(BASE + 9, BASE + 10)

    // Two IDs for each set of constraints, so a run never waits behind one with stricter ones.
    private val followUps = List(12) { JobSlots(BASE + 16 + 2 * it, BASE + 17 + 2 * it) }

    fun followUp(run: FollowUp): JobSlots =
        followUps[4 * run.network.ordinal + (if (run.charging) 2 else 0) + (if (run.batteryNotLow) 1 else 0)]

    fun slotsOf(id: Int): JobSlots? = (followUps + SOON + ANALYSIS).firstOrNull { id in it.ids }

    /** For the diagnostics. */
    fun nameOf(id: Int): String =
        when (id) {
            TRANSFER -> "user's transfer"
            PHONE -> "phone's photos"
            MODELS -> "models"
            PERIODIC -> "periodic"
            CHARGER -> "charger"
            RESUME -> "resume"
            NOW -> "now"
            in ANALYSIS.ids -> "analysis"
            in SOON.ids -> "sync soon"
            else -> "follow-up"
        }
}

/**
 * One kind of job under two IDs, as a start queues its next under the other: scheduling under the ID of
 * a start the system still holds (until its `jobFinished`) would stop that start. At most one waits.
 */
internal class JobSlots(first: Int, second: Int) {
    val ids = listOf(first, second)

    /** Starts in this process. After a process death the system runs its job again. */
    val running: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    /**
     * Queues [job], unless the one waiting is due no later and [fits]. One past due may be waiting out the
     * system's own backoff after a failure, so a run wanted now replaces it. Blocks: call on an IO thread.
     *
     * @param finishing the start now ending, whose word on what is left replaces the waiting job.
     */
    @Synchronized
    fun queue(
        scheduler: JobScheduler,
        due: Instant,
        finishing: Int? = null,
        fits: (JobInfo) -> Boolean = { true },
        job: (id: Int, extras: PersistableBundle) -> JobInfo,
    ): Boolean {
        val busy = running + listOfNotNull(finishing)
        // getPendingJob returns a running job too, so only the ID tells them apart.
        val waiting = ids.filter { it !in busy }.firstNotNullOfOrNull(scheduler::getPendingJob)
        if (finishing == null && waiting != null && fits(waiting)) {
            val waitingDue = waiting.extras.getLong(DUE, Long.MAX_VALUE)
            val overdue = waitingDue < System.currentTimeMillis() - OVERDUE_MS
            val wantedNow = due.toEpochMilli() <= System.currentTimeMillis()
            if (waitingDue <= due.toEpochMilli() && !(overdue && wantedNow)) return true
        }
        // Both IDs' starts run at once only after a process death or an ask during a run; the last to
        // end queues the next.
        val id = waiting?.id ?: ids.firstOrNull { it !in busy } ?: return true
        // Only one job waits: a second, left by a process that died, would be a start too many.
        if (busy.isEmpty()) ids.filter { it != id }.forEach(scheduler::cancel)
        // A latency counts from when its job was scheduled, so waiting jobs compare by when they are due.
        val extras = PersistableBundle().apply { putLong(DUE, due.toEpochMilli()) }
        return scheduler.schedule(job(id, extras)) == JobScheduler.RESULT_SUCCESS
    }

    private companion object {
        const val DUE = "due"

        /** Runs queued together, as the app leaves, don't replace each other. */
        const val OVERDUE_MS = 30_000L
    }
}
