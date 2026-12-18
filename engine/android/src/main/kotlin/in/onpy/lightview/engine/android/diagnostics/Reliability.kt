// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.platform.isOnPower
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Run_log
import `in`.onpy.lightview.engine.smart.analysis.Device
import `in`.onpy.lightview.engine.system.diagnostics.ExitTrace
import `in`.onpy.lightview.engine.system.diagnostics.Placement
import `in`.onpy.lightview.engine.system.health.DeviceFacts
import `in`.onpy.lightview.engine.system.health.StandbyBucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Clock
import java.time.Instant

// OEM battery managers stop apps silently; this log tells "never ran" from "stopped" or "killed".
class Reliability internal constructor(
    private val context: Context,
    private val db: CatalogDatabase,
    private val clock: Clock,
    private val metered: () -> Boolean,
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

    inner class Run internal constructor(private val id: Long) {
        // Where it ran comes first, so a long detail is the part cut.
        fun finish(outcome: Outcome, detail: String? = null) {
            val noted = listOfNotNull(placement(), detail).joinToString(" · ")
            db.runLogQueries.finish(clock.millis(), outcome.dbValue, noted.take(300), id)
        }
    }

    fun begin(work: Work, trigger: RunTrigger, foreground: Boolean): Run =
        db.transactionWithResult {
            db.runLogQueries.begin(
                work.dbValue,
                trigger.dbValue,
                clock.millis(),
                usageStats.appStandbyBucket.toLong(),
                power.isIgnoringBatteryOptimizations(context.packageName).asLong(),
                context.isOnPower().asLong(),
                metered().asLong(),
                foreground.asLong(),
            )
            val id = db.runLogQueries.lastInsertedId().executeAsOne()
            db.runLogQueries.prune(work.dbValue, KEEP_RUNS)
            Run(id)
        }

    private fun placement(): String = "${Placement.current()}, thermal ${thermalName(power.currentThermalStatus)}"

    /**
     * How the last process ended: [stoppedByUser] when the user stopped the app (Task Manager), which
     * calls no code of ours and must not be undone by resuming what it stopped.
     */
    data class LastExit(val device: Device.Exit, val stoppedByUser: Boolean)

    fun recordExits(): LastExit {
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
                db.runLogQueries.exited(exitReason(exit), exit.timestamp, exit.timestamp, exit.description)
            }
            db.runLogQueries.prune(EXIT, KEEP_RUNS)
        }
        for (exit in exits) {
            if (exit.reason != ApplicationExitInfo.REASON_ANR) continue
            val trace =
                try {
                    exit.traceInputStream?.use { ExitTrace.of(it.reader().readText()) }
                } catch (_: IOException) {
                    null
                }
            EngineLog.warn(
                "not responding at ${Instant.ofEpochMilli(exit.timestamp)}: ${exit.description}\n" +
                    (trace ?: "  no thread dump\n"),
            )
        }
        val last = exits.maxByOrNull { it.timestamp }
        val device =
            when (last?.let(::exitReason)) {
                NATIVE_CRASH -> Device.Exit.NativeCrash
                LOW_MEMORY, MEMORY_LIMIT -> Device.Exit.Memory
                else -> Device.Exit.Other
            }
        return LastExit(device, last?.reason == ApplicationExitInfo.REASON_USER_REQUESTED)
    }

    suspend fun recentRuns(limit: Long = 60): List<Run_log> =
        withContext(Dispatchers.IO) { db.runLogQueries.recent(limit).executeAsList() }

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

    // Android 17's memory limiter names itself in the description, under a reason of its own choosing.
    private fun exitReason(exit: ApplicationExitInfo) =
        if (exit.description?.contains("MemoryLimiter") == true) MEMORY_LIMIT else exitReason(exit.reason)

    private fun exitReason(reason: Int) =
        when (reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> LOW_MEMORY
            ApplicationExitInfo.REASON_CRASH -> "crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> NATIVE_CRASH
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
        private const val NATIVE_CRASH = "native crash"
        private const val LOW_MEMORY = "low memory"
        private const val MEMORY_LIMIT = "memory limit"
        private const val MAX_EXITS = 20

        private fun thermalName(status: Int) =
            when (status) {
                PowerManager.THERMAL_STATUS_NONE -> "none"
                PowerManager.THERMAL_STATUS_LIGHT -> "light"
                PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                PowerManager.THERMAL_STATUS_SEVERE -> "severe"
                PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
                else -> "status $status"
            }

        fun analysisEndedByMemory(runs: List<Run_log>): String? {
            val run =
                runs.firstOrNull { it.work == Work.Pipeline.dbValue && it.trigger == RunTrigger.Analysis.dbValue }
                    ?: return null
            if (run.outcome != null) return null
            return runs
                .filter { it.work == EXIT && it.started_at >= run.started_at }
                .minByOrNull { it.started_at }
                ?.trigger
                ?.takeIf { it == LOW_MEMORY || it == MEMORY_LIMIT }
        }

        // WorkManager's STOP_REASON_* values are JobScheduler's.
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

enum class RunTrigger(val dbValue: String) {
    Periodic("periodic"),
    Charger("charger"),
    Now("now"),
    Asked("asked"),
    FollowUp("continue"),
    Job("job"),
    Analysis("analysis"),
    Other("other"),
}
