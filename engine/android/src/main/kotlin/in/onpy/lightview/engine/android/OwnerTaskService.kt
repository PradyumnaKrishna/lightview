// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import `in`.onpy.lightview.engine.android.work.NotificationTap
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Holds the app in the foreground while a long task the user started runs (a backup to a
 * file, a restore), so Android doesn't reclaim the process partway; Samsung phones kill
 * cached processes freely. The task itself runs where it always did ([OwnerTasks.during]);
 * this only shows its notification as a `dataSync` foreground service, started and stopped
 * by [OwnerTasks].
 */
class OwnerTaskService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always enter the foreground, even when the task already ended: a service started
        // with startForegroundService that stops without doing so crashes the app.
        try {
            ServiceCompat.startForeground(
                this,
                Notifications.OWNER_TASK,
                OwnerTasks.shown,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (_: ForegroundServiceStartNotAllowedException) {
            // Refused (dataSync's daily time used up): the task runs on, unprotected.
            stopSelf()
            return START_NOT_STICKY
        }
        // Only once in the foreground may it be stopped from outside (stopIfIdle): stopped
        // before, Android would crash the app for not entering it. A task that ended
        // before this point is covered by the check below.
        live = this
        stopIfIdle()
        return START_NOT_STICKY
    }

    /** Android 15's limit on `dataSync` time was reached: stop now, or the app is crashed. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        if (live === this) live = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun stopIfIdle() {
        if (OwnerTasks.running.get() == 0) stopSelf()
    }

    internal companion object {
        @Volatile private var live: OwnerTaskService? = null

        fun stopIfIdle(context: Context) {
            ContextCompat.getMainExecutor(context).execute { live?.stopIfIdle() }
        }
    }
}

/** Runs user-started tasks with [OwnerTaskService] holding the foreground. */
internal class OwnerTasks(context: Context) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(NotificationManager::class.java)

    /**
     * Runs [block] in the foreground, its notification titled [title] and its line following
     * [progress] ([line] words it). When Android refuses a foreground service (the app is not
     * in front, which a user's tap rules out), the task still runs, unprotected.
     */
    suspend fun <P : Any, T> during(
        title: String,
        progress: Flow<P?>,
        line: (P) -> String,
        block: suspend () -> T,
    ): T {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Backups", NotificationManager.IMPORTANCE_LOW))

        fun build(text: String?) =
            Notification
                .Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(Notifications.open(app, NotificationTap.BACKUP))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
        shown = build(null)
        running.incrementAndGet()
        val service = Intent(app, OwnerTaskService::class.java)
        try {
            app.startForegroundService(service)
        } catch (_: ForegroundServiceStartNotAllowedException) {
        }
        return try {
            coroutineScope {
                val follow =
                    launch {
                        // At most once a second: Android drops faster updates of a notification anyway.
                        progress.filterNotNull().conflate().collect {
                            build(line(it)).also { n ->
                                shown = n
                                manager.notify(Notifications.OWNER_TASK, n)
                            }
                            delay(SHOW_EVERY_MS)
                        }
                    }
                try {
                    block()
                } finally {
                    follow.cancel()
                }
            }
        } finally {
            if (running.decrementAndGet() == 0) {
                OwnerTaskService.stopIfIdle(app)
                manager.cancel(Notifications.OWNER_TASK)
            }
        }
    }

    internal companion object {
        // Shared through the process because Android creates the service, not us. A backup and a
        // restore can overlap; the service then shows the one that moved last.
        @Volatile lateinit var shown: Notification
            private set

        val running = AtomicInteger()

        private const val CHANNEL = "lightview.backups"
        private const val SHOW_EVERY_MS = 1_000L
    }
}
