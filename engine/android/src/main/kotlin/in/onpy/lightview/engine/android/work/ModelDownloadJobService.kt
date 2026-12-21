// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.appScope
import `in`.onpy.lightview.engine.android.notices.Notifications
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.smart.ModelDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.NumberFormat
import java.util.concurrent.ConcurrentHashMap

/** Runs [ModelDownloads.run] as a user-initiated data transfer job, held to no quota or time limit. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class ModelDownloadJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val running = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val notice = ModelNotice(this, ongoing = true)

        fun show(notification: Notification) =
            setNotification(params, ModelNotice.ID, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
        // Android requires it before the engine, which may take seconds to start, can name the download.
        show(notice.build(notice.title(null)))
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                var retry = false
                try {
                    notice.during(applicationContext.startedEngine().smartFeatures.downloads, ::show)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Showing progress after a stop throws too; only a live job's failure is one.
                    if (isActive) {
                        EngineLog.error("model download job failed", e)
                        retry = true
                    }
                } finally {
                    if (running.remove(params.jobId, job)) jobFinished(params, retry)
                }
            }
        running[params.jobId] = job
        job.start()
        return true
    }

    // Any other stop (the network lost, the phone hot) runs again: the user still wants the download.
    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        if (params.stopReason != JobParameters.STOP_REASON_USER) return true
        applicationContext.appScope.launch {
            applicationContext
                .startedEngine()
                .smartFeatures.downloads
                .stoppedByUser()
        }
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/**
 * Runs [ModelDownloads.run] where a user-initiated job can't (Android 12 and 13, or refused), in
 * passes under JobScheduler's ten-minute limit; each resumes from the kept bytes. A stop the system
 * makes runs again. A force stop is caught when the engine next opens.
 */
class ModelDownloadWorker(context: Context, params: WorkerParameters, private val engine: () -> LightViewEngine) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Not ongoing: a process that dies mid-download leaves it, and nothing else would remove it.
        val notice = ModelNotice(applicationContext, ongoing = false)
        val ended =
            try {
                withTimeoutOrNull(JOB_PASS.toMillis()) {
                    notice.during(startedEngine(engine).smartFeatures.downloads) {
                        Notifications.post(applicationContext, ModelNotice.ID, it)
                    }
                }
            } finally {
                notice.dismiss()
            }
        return if (ended == null) Result.retry() else Result.success()
    }
}

internal class ModelNotice(context: Context, private val ongoing: Boolean) {
    private val app = context.applicationContext

    fun build(title: String, percent: Int? = null): Notification {
        Notifications.createChannels(app)
        return Notification
            .Builder(app, Notifications.TRANSFERS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(percent?.let { NumberFormat.getPercentInstance().format(it / 100.0) })
            .setContentIntent(Notifications.open(app, null))
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .build()
    }

    fun title(want: ModelDownloads.Want?): String {
        val name =
            when (want) {
                is ModelDownloads.Want.Mode -> R.string.lv_models_most_accurate
                is ModelDownloads.Want.Turn -> name(want.component)
                null -> return app.getString(R.string.lv_models_downloading)
            }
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
