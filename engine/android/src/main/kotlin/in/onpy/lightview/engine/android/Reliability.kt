// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.usage.UsageStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.util.Log
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Run_log
import `in`.onpy.lightview.engine.library.DeviceFacts
import `in`.onpy.lightview.engine.library.StandbyBucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Evidence that background work runs: a log of runs (what started each, how it ended,
 * the system's stop reason, the device's state) and of how the app's process ended, and
 * the device's facts that [Health] judges.
 *
 * Logcat does not survive, and OEM battery managers stop apps silently, so this is
 * how the user, and a diagnostics report, can tell "Android never ran it" from "it
 * ran and was stopped" or "the app was killed".
 */
class Reliability internal constructor(
    private val context: Context,
    private val db: CatalogDatabase,
    private val clock: Clock,
) {
    // Index, previews and sync are runs logged by older builds.
    enum class Work(val dbValue: String) { Pipeline("pipeline"), Index("index"), Previews("previews"), Sync("sync") }

    enum class Outcome(val dbValue: String) {
        Done("done"),

        More("more"),

        Waiting("waiting"),

        Stopped("stopped"),

        Failed("failed"),

        Paused("paused"),
    }

    inner class Run internal constructor(
        private val id: Long,
        private val work: Work,
        private val trigger: RunTrigger,
    ) {
        /** Logs how the run ended, here and to logcat. */
        fun finish(outcome: Outcome, detail: String? = null) {
            Log.i(
                TAG,
                "${work.dbValue} run (${trigger.dbValue}) ended: ${outcome.dbValue}${detail?.let {
                    ", $it"
                }.orEmpty()}",
            )
            db.runLogQueries.finish(clock.millis(), outcome.dbValue, detail?.take(300), id)
        }
    }

    /** Logs a run starting now, with the device's state; keeps the newest [KEEP_RUNS] of its [work]. */
    fun begin(work: Work, trigger: RunTrigger, foreground: Boolean): Run =
        db.transactionWithResult {
            db.runLogQueries.begin(
                work.dbValue,
                trigger.dbValue,
                clock.millis(),
                usageStats.appStandbyBucket.toLong(),
                power.isIgnoringBatteryOptimizations(context.packageName).asLong(),
                context.isOnPower().asLong(),
                context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered.asLong(),
                foreground.asLong(),
            )
            val id = db.runLogQueries.lastInsertedId().executeAsOne()
            db.runLogQueries.prune(work.dbValue, KEEP_RUNS)
            Run(id, work, trigger)
        }

    /** Logs how the app's process ended since the last time; call when the engine opens. */
    fun recordExits() {
        val since =
            db.runLogQueries
                .lastExitAt()
                .executeAsOne()
                .at ?: 0
        val exits =
            context
                .getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, 0, MAX_EXITS)
                .filter { it.timestamp > since }
        db.transaction {
            for (exit in exits.sortedBy { it.timestamp }) {
                db.runLogQueries.exited(exitReason(exit.reason), exit.timestamp, exit.timestamp, exit.description)
            }
            db.runLogQueries.prune(EXIT, KEEP_RUNS)
        }
    }

    /** The newest runs and exits first. */
    suspend fun recentRuns(limit: Long = 60): List<Run_log> =
        withContext(Dispatchers.IO) { db.runLogQueries.recent(limit).executeAsList() }

    /**
     * Background runs as Settings › Background lists them, newest first: process exits
     * left out, and alike runs in a row (same work, trigger and outcome) counted as one.
     */
    suspend fun runs(limit: Long = 60): List<RunSummary> =
        recentRuns(limit).mapNotNull { it.summary() }.fold(mutableListOf()) { runs, run ->
            val last = runs.lastOrNull()
            if (last != null && last.work == run.work && last.trigger == run.trigger && last.outcome == run.outcome) {
                runs[runs.lastIndex] = last.copy(times = last.times + 1, startedAt = run.startedAt)
            } else {
                runs += run
            }
            runs
        }

    private fun Run_log.summary(): RunSummary? {
        val work =
            when (work) {
                "index" -> RunWork.Indexing
                "previews" -> RunWork.Previews
                "sync" -> RunWork.Sync
                "pipeline" -> RunWork.Pipeline
                else -> return null
            }
        val outcome =
            when (outcome) {
                "done" -> RunOutcome.Finished
                "more" -> RunOutcome.TimeUp
                "waiting" -> RunOutcome.Offline
                "stopped" -> RunOutcome.Stopped
                "failed" -> RunOutcome.Failed
                "paused" -> RunOutcome.Paused
                else -> RunOutcome.Running
            }
        val started = Instant.ofEpochMilli(started_at)
        return RunSummary(
            work,
            RunTrigger.entries.firstOrNull { it.dbValue == trigger } ?: RunTrigger.Other,
            outcome,
            started,
            Duration.ofMillis((finished_at ?: started_at) - started_at),
            1,
        )
    }

    /** What the phone says about background work now, for [Health]. */
    fun deviceFacts(): DeviceFacts {
        val bucket = usageStats.appStandbyBucket
        return DeviceFacts(
            batteryExempt = power.isIgnoringBatteryOptimizations(context.packageName),
            rationed = bucket > UsageStatsManager.STANDBY_BUCKET_FREQUENT,
            bucket =
                when (bucket) {
                    UsageStatsManager.STANDBY_BUCKET_ACTIVE -> StandbyBucket.Active
                    UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> StandbyBucket.WorkingSet
                    UsageStatsManager.STANDBY_BUCKET_FREQUENT -> StandbyBucket.Frequent
                    UsageStatsManager.STANDBY_BUCKET_RARE -> StandbyBucket.Rare
                    UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> StandbyBucket.Restricted
                    else -> StandbyBucket.Other
                },
            powerSave = power.isPowerSaveMode,
            backgroundRestricted = context.getSystemService(ActivityManager::class.java).isBackgroundRestricted,
            samsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true),
            freeBytes = StatFs(context.noBackupFilesDir.path).availableBytes,
        )
    }

    private val power get() = context.getSystemService(PowerManager::class.java)
    private val usageStats get() = context.getSystemService(UsageStatsManager::class.java)

    private fun Boolean.asLong() = if (this) 1L else 0L

    private fun exitReason(reason: Int) =
        when (reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
            ApplicationExitInfo.REASON_CRASH -> "crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
            ApplicationExitInfo.REASON_ANR -> "not responding"
            ApplicationExitInfo.REASON_SIGNALED -> "killed by the system"
            ApplicationExitInfo.REASON_OTHER -> "killed by the system (other)"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much battery or CPU"
            ApplicationExitInfo.REASON_FREEZER -> "frozen"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user"
            ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
            ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "app updated"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"
            ApplicationExitInfo.REASON_EXIT_SELF -> "exited"
            else -> "reason $reason"
        }

    companion object {
        private const val KEEP_RUNS = 300L
        private const val EXIT = "exit"
        private const val MAX_EXITS = 20

        /**
         * A stop reason (WorkManager's `WorkInfo.STOP_REASON_*`, the same values as
         * JobScheduler's) in words.
         */
        fun stopReason(reason: Int): String =
            when (reason) {
                1 -> "cancelled by the app"
                2 -> "preempted"
                3 -> "time limit"
                4 -> "device state"
                5 -> "battery low"
                6 -> "no longer charging"
                7 -> "network lost"
                8 -> "device no longer idle"
                9 -> "storage low"
                10 -> "quota used up"
                11 -> "background restricted"
                12 -> "app standby"
                13 -> "stopped by the user"
                14 -> "system processing"
                15 -> "launch time estimate changed"
                -128 -> "foreground service time limit"
                else -> "reason $reason"
            }
    }
}

enum class RunWork { Pipeline, Indexing, Previews, Sync }

/**
 * What started a run, as the run log keeps it: a periodic request, the one that waits for
 * the charger, the user's run now, work asked for, a follow-up, a data transfer job; or
 * [Other], for a run logged by another build.
 */
enum class RunTrigger(val dbValue: String) {
    Periodic("periodic"),
    Charger("charger"),
    Now("now"),
    Asked("asked"),
    FollowUp("continue"),
    Job("job"),
    Other("other"),
}

/** How a run ended; [Running] while it runs, or when the process was killed during it. */
enum class RunOutcome { Finished, TimeUp, Offline, Stopped, Failed, Paused, Running }

/** A background run, or [times] alike ones in a row; [startedAt] the earliest of them. */
data class RunSummary(
    val work: RunWork,
    val trigger: RunTrigger,
    val outcome: RunOutcome,
    val startedAt: Instant,
    val took: Duration,
    val times: Int,
)
