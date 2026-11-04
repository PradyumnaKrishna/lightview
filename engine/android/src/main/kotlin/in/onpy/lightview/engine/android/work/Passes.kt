// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.text.format.Formatter
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import `in`.onpy.lightview.engine.android.EngineStatus
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.PassResult
import `in`.onpy.lightview.engine.android.Reliability
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.scan.ScanStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs one background pass as this worker:
 * - does nothing while downloads are paused;
 * - runs in the foreground when allowed ([promoteIfAllowed]), still within [JOB_PASS];
 * - logs the run and how it ended ([Reliability]), with the system's stop reason;
 * - queues a follow-up ([continueLater]) when work is left, and retries with backoff
 *   after a source failure or an unexpected one;
 * - removes its notification however it ends.
 */
internal suspend fun CoroutineWorker.runPass(
    engine: () -> LightViewEngine,
    work: Reliability.Work,
    notification: WorkNotification,
    continueLater: suspend (LightViewEngine) -> Unit,
    pass: suspend (engine: LightViewEngine, deadline: Instant, notification: WorkNotification) -> PassResult,
): ListenableWorker.Result {
    var run: Reliability.Run? = null
    return try {
        val engine = withContext(Dispatchers.IO) { engine() } // the first use opens the databases
        if (engine.downloadsPaused()) return ListenableWorker.Result.success()
        val foreground = promoteIfAllowed(notification, engine.settings().workInForeground)
        run = withContext(Dispatchers.IO) { engine.reliability.begin(work, triggerOf(tags), foreground) }
        val result = pass(engine, Instant.now().plus(JOB_PASS), notification)
        val storageFull = result.storageFull
        when {
            // Retrying would only find the phone full again; the next scheduled pass checks.
            storageFull != null -> {
                run.finish(Reliability.Outcome.Waiting, "Storage low: ${storageFull.detail}")
                ListenableWorker.Result.success()
            }

            result.moreWork -> {
                run.finish(Reliability.Outcome.More)
                continueLater(engine)
                ListenableWorker.Result.success()
            }

            result.sourceFailed -> {
                run.finish(Reliability.Outcome.Waiting)
                ListenableWorker.Result.retry()
            }

            // Every other outcome (lost access, unreadable files, a spent budget) is
            // recorded in the catalog and shown to the user, so the pass succeeded.
            else -> {
                run.finish(Reliability.Outcome.Done)
                ListenableWorker.Result.success()
            }
        }
    } catch (e: CancellationException) {
        run?.finish(Reliability.Outcome.Stopped, Reliability.stopReason(stopReason))
        throw e
    } catch (e: Exception) {
        // A full disk can fail the run log itself, before the pass checks for space.
        val full = LocalStorage.fullIn(e)
        if (full != null) {
            runCatching { run?.finish(Reliability.Outcome.Waiting, "Storage full: ${full.detail}") }
            return ListenableWorker.Result.success()
        }
        Log.e("LightView", "${work.dbValue} pass failed", e)
        run?.finish(Reliability.Outcome.Failed, e.toString())
        ListenableWorker.Result.retry()
    } finally {
        notification.dismiss()
    }
}

/** Tags a request with what started it, for the run log. */
internal fun trigger(name: String) = "$TRIGGER$name"

private fun triggerOf(tags: Set<String>) = tags.firstOrNull { it.startsWith(TRIGGER) }?.removePrefix(TRIGGER) ?: "other"

private const val TRIGGER = "trigger:"

/**
 * A WorkManager pass stops itself before JobScheduler's ten-minute limit, in the
 * foreground too: promoting a worker starts a foreground service, but its job keeps
 * running under JobScheduler, which still times it out at ten minutes. Each timeout
 * counts against the app (Android 16+ allows a few a day), and past that it treats
 * the app as buggy and stops honouring its battery exemption, delaying every later
 * pass. Work left over goes to a follow-up pass instead.
 */
internal val JOB_PASS: Duration = Duration.ofMinutes(8)

/** A pass in a user-initiated data transfer job ([TransferJobs]), which no ten-minute limit applies to. */
internal val TRANSFER_JOB_PASS: Duration = Duration.ofMinutes(30)

/**
 * Runs this worker as a `dataSync` foreground service with [notification], when the
 * user allows it ([allowed]) and the app is exempt from battery optimisation: only
 * then may background work start a foreground service (Android 12+), as Immich and
 * Nextcloud do. A refusal (for example, Android 15's six hours a day of `dataSync`)
 * leaves it a normal job.
 *
 * @return true when the pass now runs in the foreground.
 */
internal suspend fun CoroutineWorker.promoteIfAllowed(notification: WorkNotification, allowed: Boolean): Boolean {
    val power = applicationContext.getSystemService(PowerManager::class.java)
    if (!allowed || !power.isIgnoringBatteryOptimizations(applicationContext.packageName)) return false
    return try {
        setForeground(
            ForegroundInfo(
                notification.id,
                notification.build("Starting"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            ),
        )
        true
    } catch (_: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException, or the type's daily time used up.
        false
    }
}

/** An index pass's progress line: listing, then reading details, then local work. */
internal fun indexProgress(status: EngineStatus): String {
    val numbers = NumberFormat.getIntegerInstance()
    val listing = status.folders.mapNotNull { it.lastScan }.filter { it.status == ScanStatus.Running }
    val pending = status.folders.sumOf { it.pendingMetadata }
    return when {
        listing.isNotEmpty() -> "Checking for new files · ${numbers.format(listing.sumOf { it.seen })} listed"
        pending > 0 -> "Reading photo details · ${numbers.format(pending)} left"
        else -> "Preparing thumbnails"
    }
}

/** A preview pass's progress line. */
internal fun previewProgress(context: Context, kept: Int, bytes: Long) =
    "$kept previews, ${Formatter.formatShortFileSize(context, bytes)} so far"
