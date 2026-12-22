// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.diagnostics

import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager
import `in`.onpy.lightview.engine.android.platform.isOnPower
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Run_log
import `in`.onpy.lightview.engine.common.Placement
import `in`.onpy.lightview.engine.system.diagnostics.ExitLog
import `in`.onpy.lightview.engine.system.diagnostics.ExitReason
import `in`.onpy.lightview.engine.system.diagnostics.RUNS_KEPT_PER_WORK
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.time.Clock

// OEM battery managers stop apps silently; this log tells "never ran" from "stopped" or "killed".
class Reliability internal constructor(
    private val context: Context,
    private val db: CatalogDatabase,
    private val clock: Clock,
    private val io: CoroutineDispatcher,
    private val metered: () -> Boolean,
) {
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

    fun begin(trigger: RunTrigger, foreground: Boolean): Run {
        // Capture binder and sticky-broadcast facts before taking the catalog write lock.
        val startedAt = clock.millis()
        val standby = usageStats.appStandbyBucket.toLong()
        val exempt = power.isIgnoringBatteryOptimizations(context.packageName).asLong()
        val onPower = context.isOnPower().asLong()
        val isMetered = metered().asLong()
        return db.transactionWithResult {
            db.runLogQueries.begin(
                WORK,
                trigger.dbValue,
                startedAt,
                standby,
                exempt,
                onPower,
                isMetered,
                foreground.asLong(),
            )
            val id = db.runLogQueries.lastInsertedId().executeAsOne()
            db.runLogQueries.prune(WORK, RUNS_KEPT_PER_WORK)
            Run(id)
        }
    }

    private fun placement(): String = "${Placement.current()}, thermal ${thermalName(power.currentThermalStatus)}"

    suspend fun recentRuns(limit: Long = 60): List<Run_log> =
        withContext(io) { db.runLogQueries.recent(limit).executeAsList() }

    private val power get() = context.getSystemService(PowerManager::class.java)
    private val usageStats get() = context.getSystemService(UsageStatsManager::class.java)

    private fun Boolean.asLong() = if (this) 1L else 0L

    companion object {
        // Every run covers every lane; older builds also logged "index", "previews" and "sync".
        private const val WORK = "pipeline"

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
                runs.firstOrNull { it.work == WORK && it.trigger == RunTrigger.Analysis.dbValue }
                    ?: return null
            if (run.outcome != null) return null
            return runs
                .filter { it.work == ExitLog.WORK && it.started_at >= run.started_at }
                .minByOrNull { it.started_at }
                ?.trigger
                ?.takeIf { ExitReason.of(it)?.memory == true }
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
                16 -> "timeout abandoned"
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
