// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.format.Formatter
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.EngineSettings
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/**
 * Downloads master previews in the background, newest first, within the daily budget.
 *
 * Plain WorkManager work, not a foreground service: Android does not let constrained
 * background work start a `dataSync` foreground service, and caps that type's daily
 * time. Each pass stops before WorkManager's ~10 minute limit and queues a follow-up
 * if masters remain. While a pass runs it shows a progress notification with a
 * **Pause** action, removed when the pass ends however it ends.
 */
class PreviewWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val notifications = PreviewNotifications(applicationContext)
        return try {
            val engine = withContext(Dispatchers.IO) { engine() } // the first use opens the databases
            notifications.show(kept = 0, bytes = 0)
            val result =
                engine.fetchMasters(deadline = Instant.now().plus(PASS_DURATION)) { kept, bytes ->
                    notifications.show(kept, bytes)
                }
            if (result.moreWork) engine.continuePreviews()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Preview pass failed", e)
            Result.retry()
        } finally {
            notifications.dismiss()
        }
    }

    private companion object {
        const val TAG = "LightViewPreviews"
        val PASS_DURATION: Duration = Duration.ofMinutes(8)
    }
}

/**
 * The pass's progress notification, with a Pause action; tapping it opens the app.
 * Shown only if notifications are allowed, and updated at most once a second (Android
 * drops faster updates).
 */
internal class PreviewNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var lastShown = 0L

    private val builder by lazy {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Preview downloads", NotificationManager.IMPORTANCE_LOW),
        )
        val pause =
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, PausePreviewsReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val open =
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE)
            }
        Notification
            .Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading previews")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Pause", pause).build())
    }

    fun show(kept: Int, bytes: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastShown < 1_000 || !manager.areNotificationsEnabled()) return
        lastShown = now
        builder.setContentText("$kept previews, ${Formatter.formatShortFileSize(context, bytes)} this pass")
        manager.notify(ID, builder.build())
    }

    fun dismiss() = manager.cancel(ID)

    private companion object {
        const val CHANNEL = "lightview.previews"
        const val ID = 1
    }
}

/**
 * The notification's Pause action: records the pause and stops the pass. It writes
 * the setting and cancels the work directly, without opening the engine's databases,
 * so it finishes well inside a broadcast's time limit. The engine sees the setting
 * change and stops on-screen fetches too.
 */
class PausePreviewsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SettingsStore(context.applicationContext).update { it.copy(previewsPaused = true) }
                PreviewWork.cancel(WorkManager.getInstance(context))
            } finally {
                pending.finish()
            }
        }
    }
}

/** The unique work and request shape for master downloads. */
internal object PreviewWork {
    /** One name for a pass and its follow-ups, so replacing or cancelling it covers both. */
    const val PREVIEWS = "lightview.previews"

    /**
     * Queues a pass unless paused. [policy] KEEP after an index pass; REPLACE when
     * settings change, so new constraints apply to the pass and any follow-up.
     */
    fun enqueue(workManager: WorkManager, settings: EngineSettings, policy: ExistingWorkPolicy) {
        if (settings.previewsPaused) return
        workManager.enqueueUniqueWork(PREVIEWS, policy, request(settings))
    }

    /** Queues a follow-up after the running pass. */
    fun continueLater(workManager: WorkManager, settings: EngineSettings) =
        enqueue(workManager, settings, ExistingWorkPolicy.APPEND_OR_REPLACE)

    fun cancel(workManager: WorkManager) {
        workManager.cancelUniqueWork(PREVIEWS)
    }

    /** Whether a pass is running now. Blocks; call on an IO thread. */
    fun isRunning(workManager: WorkManager) =
        workManager.getWorkInfosForUniqueWork(PREVIEWS).get().any { it.state == WorkInfo.State.RUNNING }

    fun constraints(settings: EngineSettings): Constraints =
        Constraints
            .Builder()
            .setRequiredNetworkType(IndexWork.networkType(settings))
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(settings.mastersWhileChargingOnly)
            .build()

    private fun request(settings: EngineSettings) =
        OneTimeWorkRequestBuilder<PreviewWorker>().setConstraints(constraints(settings)).build()
}
