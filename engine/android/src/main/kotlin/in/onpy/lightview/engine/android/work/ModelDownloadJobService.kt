// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobParameters
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.appScope
import `in`.onpy.lightview.engine.android.notices.Notifications
import `in`.onpy.lightview.engine.android.runAsync
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.smart.ModelDownloads
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.NumberFormat

/**
 * Runs [ModelDownloads.run] as a user-initiated data transfer job, held to no quota or time limit. On
 * Android 12 and 13, or where the system refuses one, as an expedited job in passes under the ten-minute
 * limit, each resuming from the kept bytes.
 */
class ModelDownloadJobService : EngineJobService() {
    private val notice by lazy { ModelNotice(this) }

    // Android requires it before the engine, which may take seconds to start, can name the download.
    override fun starting(params: JobParameters) = show(params, notice.build(notice.title(null)))

    private fun show(params: JobParameters, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setNotification(params, ModelNotice.ID, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
        } else {
            Notifications.post(this, ModelNotice.ID, notification)
        }
    }

    override suspend fun run(params: JobParameters): Boolean {
        val downloads = applicationContext.startedEngine().smartFeatures.downloads
        val job = currentCoroutineContext().job

        // Showing progress after a stop would throw: only a live job has a notification.
        suspend fun download() = notice.during(downloads) { if (job.isActive) show(params, it) }
        val limited = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || !params.isUserInitiatedJob
        if (!limited) {
            download()
            return false
        }
        return withTimeoutOrNull(JOB_PASS.toMillis()) { download() } == null
    }

    override fun ending(params: JobParameters) = notice.dismiss()

    // Any other stop (the network lost, the phone hot) runs again: the user still wants the download.
    override fun stopped(params: JobParameters): Boolean {
        if (params.stopReason != JobParameters.STOP_REASON_USER) return true
        applicationContext.appScope.launch { applicationContext.cancelModelDownloads() }
        return false
    }
}

private suspend fun Context.cancelModelDownloads() = startedEngine().smartFeatures.downloads.stoppedByUser()

/**
 * The notification's Stop. Task Manager's own ends the whole process, other work with it, and tells the
 * app nothing.
 */
class StopModelDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runAsync(context) { context.cancelModelDownloads() }
    }
}

internal class ModelNotice(context: Context) {
    private val app = context.applicationContext

    private val stop =
        PendingIntent.getBroadcast(
            app,
            0,
            Intent(app, StopModelDownloadReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )

    fun build(title: String, percent: Int? = null): Notification {
        Notifications.createChannels(app)
        return Notification
            .Builder(app, Notifications.TRANSFERS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(percent?.let { NumberFormat.getPercentInstance().format(it / 100.0) })
            .setContentIntent(Notifications.open(app, null))
            // A process that dies on Android 12 or 13 leaves it, and nothing else would remove it there.
            .setOngoing(Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, app.getString(R.string.lv_models_stop), stop).build())
            .build()
    }

    fun title(want: Component?): String {
        val name = want?.let(::name) ?: return app.getString(R.string.lv_models_downloading)
        return app.getString(R.string.lv_models_downloading_title, app.getString(name))
    }

    private fun name(component: Component) =
        when (component) {
            Component.People -> R.string.lv_models_people
            Component.PhotoSearch -> R.string.lv_models_photo_search
        }

    suspend fun during(downloads: ModelDownloads, show: (Notification) -> Unit) =
        coroutineScope {
            show(build(title(downloads.firstWanted())))
            val follow =
                launch {
                    // At most once a second: Android drops faster updates of a notification anyway.
                    downloads.progress.conflate().collect {
                        if (it != null) show(build(title(downloads.firstWanted()), it.percent))
                        delay(SHOW_EVERY_MS)
                    }
                }
            try {
                downloads.run()
            } finally {
                follow.cancel()
            }
        }

    fun dismiss() = app.getSystemService(NotificationManager::class.java).cancel(ID)

    companion object {
        const val ID = Notifications.MODEL_DOWNLOAD

        private const val SHOW_EVERY_MS = 1_000L
    }
}
