// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.usage.UsageStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Run_log
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.StorageFull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Evidence that background work runs, and what holds it back: a log of runs (what
 * started each, how it ended, the system's stop reason, the device's state) and of how
 * the app's process ended, plus health checks computed from durable facts only, never
 * from whether a job "succeeded".
 *
 * Logcat does not survive, and OEM battery managers stop apps silently, so this is
 * how the user, and a diagnostics report, can tell "Android never ran it" from "it
 * ran and was stopped" or "the app was killed".
 */
class Reliability internal constructor(
    private val context: Context,
    private val db: CatalogDatabase,
    private val clock: Clock,
    /** Drive remotes using rclone's shared Google client; empty when none, or no rclone config. */
    private val remotesWithoutOwnClient: () -> List<String> = { emptyList() },
    /** Today's download limit is used up, so details wait for tomorrow. */
    private val budgetSpent: suspend () -> Boolean = { false },
    /** Why the latest background pass paused for storage; null when it did not. */
    private val storagePaused: () -> StorageFull? = { null },
) {
    enum class Work(val dbValue: String) { Index("index"), Previews("previews") }

    enum class Outcome(val dbValue: String) {
        Done("done"),

        More("more"),

        Waiting("waiting"),

        Stopped("stopped"),

        Failed("failed"),
    }

    /** A run being logged; [finish] it once. */
    inner class Run internal constructor(private val id: Long) {
        fun finish(outcome: Outcome, detail: String? = null) {
            db.runLogQueries.finish(clock.millis(), outcome.dbValue, detail?.take(300), id)
        }
    }

    /** Logs a run starting now, with the device's state; keeps the newest [KEEP_RUNS]. */
    fun begin(work: Work, trigger: String, foreground: Boolean): Run =
        db.transactionWithResult {
            db.runLogQueries.begin(
                work.dbValue,
                trigger,
                clock.millis(),
                usageStats.appStandbyBucket.toLong(),
                power.isIgnoringBatteryOptimizations(context.packageName).asLong(),
                context.getSystemService(BatteryManager::class.java).isCharging.asLong(),
                context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered.asLong(),
                foreground.asLong(),
            )
            val id = db.runLogQueries.lastInsertedId().executeAsOne()
            db.runLogQueries.prune(KEEP_RUNS)
            Run(id)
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
        }
    }

    /** The newest runs and exits first. */
    suspend fun recentRuns(limit: Long = 60): List<Run_log> =
        withContext(Dispatchers.IO) { db.runLogQueries.recent(limit).executeAsList() }

    /**
     * Every check, each true when fine, false when it holds work back, or null when the
     * app cannot tell (Samsung's sleeping-apps lists have no API).
     */
    suspend fun checks(): List<HealthCheck> =
        withContext(Dispatchers.IO) {
            val now = clock.instant()
            buildList {
                val walks = db.runLogQueries.lastCompleteWalks().executeAsList()
                if (walks.isNotEmpty()) {
                    val due = now.minus(LISTING_DUE).toEpochMilli()
                    val stale = walks.filter { (it.finished_at ?: 0) < due }
                    add(
                        HealthCheck(
                            HealthKind.Listing,
                            stale.isEmpty(),
                            walks.joinToString("\n") { "${it.display_name}: ${ago(it.finished_at, now) ?: "never"}" },
                        ),
                    )
                }
                val oldest =
                    db.runLogQueries
                        .oldestPendingMetadata()
                        .executeAsOne()
                        .since
                add(
                    HealthCheck(
                        HealthKind.Details,
                        oldest == null || oldest > now.minus(DETAILS_DUE).toEpochMilli(),
                        when {
                            oldest == null -> "Every file's details are read"
                            budgetSpent() -> "Waiting since ${ago(oldest, now)}; today's download limit is used up"
                            else -> "Waiting since ${ago(oldest, now)}"
                        },
                    ),
                )
                val lastRun =
                    db.runLogQueries
                        .lastFinishedRun()
                        .executeAsOne()
                        .at
                add(
                    HealthCheck(
                        HealthKind.LastRun,
                        lastRun != null && lastRun > now.minus(RUN_DUE).toEpochMilli(),
                        ago(lastRun, now)?.let { "Last finished $it" } ?: "No background run has finished yet",
                    ),
                )
                val exempt = power.isIgnoringBatteryOptimizations(context.packageName)
                add(HealthCheck(HealthKind.BatteryExempt, exempt, ""))
                val shared = remotesWithoutOwnClient()
                if (shared.isNotEmpty()) add(HealthCheck(HealthKind.DriveClient, false, shared.joinToString()))
                val bucket = usageStats.appStandbyBucket
                val rationed = bucket > UsageStatsManager.STANDBY_BUCKET_FREQUENT
                add(HealthCheck(HealthKind.StandbyBucket, !rationed, bucketName(bucket)))
                add(HealthCheck(HealthKind.PowerSave, !power.isPowerSaveMode, ""))
                val restricted = context.getSystemService(ActivityManager::class.java).isBackgroundRestricted
                add(HealthCheck(HealthKind.BackgroundRestricted, !restricted, ""))
                if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                    add(HealthCheck(HealthKind.SamsungSleeping, null, ""))
                }
                val free = StatFs(context.noBackupFilesDir.path).availableBytes
                val paused = storagePaused()
                add(
                    HealthCheck(
                        HealthKind.Storage,
                        free >= MIN_FREE_BYTES && paused == null,
                        if (paused == null && free >= LocalStorage.FLOOR_BYTES) {
                            "${free / 1_000_000_000} GB free"
                        } else {
                            // Below the floor, the next pass would pause too.
                            "${free / 1_000_000} MB free. Background work is paused until " +
                                "${LocalStorage.FLOOR_BYTES / 1_000_000} MB are free, then resumes on its own; " +
                                "nothing kept is deleted to make room." + (paused?.let { "\n${it.detail}" } ?: "")
                        },
                    ),
                )
            }
        }

    private val power get() = context.getSystemService(PowerManager::class.java)
    private val usageStats get() = context.getSystemService(UsageStatsManager::class.java)

    private fun Boolean.asLong() = if (this) 1L else 0L

    /** "3 h ago", "2 d ago"; null for null. */
    private fun ago(millis: Long?, now: Instant): String? {
        val elapsed = Duration.between(Instant.ofEpochMilli(millis ?: return null), now)
        return when {
            elapsed.toMinutes() < 1 -> "just now"
            elapsed.toHours() < 1 -> "${elapsed.toMinutes()} min ago"
            elapsed.toDays() < 1 -> "${elapsed.toHours()} h ago"
            else -> "${elapsed.toDays()} d ago"
        }
    }

    private fun bucketName(bucket: Int) =
        when (bucket) {
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "Active"
            UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "Working set"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "Frequent"
            UsageStatsManager.STANDBY_BUCKET_RARE -> "Rare: about 10 minutes of background work a day"
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "Restricted: background work about once a day"
            else -> "Bucket $bucket"
        }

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
        private const val MAX_EXITS = 20
        private const val MIN_FREE_BYTES = 1_000_000_000L
        private val LISTING_DUE = Duration.ofHours(48)
        private val DETAILS_DUE = Duration.ofHours(24)
        private val RUN_DUE = Duration.ofHours(36)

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

/** One health check; see [Reliability.checks]. */
data class HealthCheck(val kind: HealthKind, val ok: Boolean?, val detail: String)

enum class HealthKind {
    /** Each folder had a complete listing (needed to notice deletions) within 48 hours. */
    Listing,

    /** No file has waited more than a day for its details. */
    Details,

    /** A background run finished within 36 hours. */
    LastRun,
    BatteryExempt,

    /** Android's standby bucket for the app; rare and restricted allow little background work. */
    StandbyBucket,
    PowerSave,
    BackgroundRestricted,

    /** Samsung puts unused apps to sleep; the app cannot tell, so the user checks. */
    SamsungSleeping,

    /** A Drive remote uses rclone's shared Google client, which Google throttles; listed only when one does. */
    DriveClient,

    /**
     * At least 1 GB free and no pass paused for storage; below [LocalStorage.FLOOR_BYTES],
     * or after a write found the disk full, background work pauses until space is freed.
     */
    Storage,
}
