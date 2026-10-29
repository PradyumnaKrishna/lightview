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
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * A pass's progress notification, so the user can see the app working while it is
 * closed: a title, a line of progress and a **Pause** action that pauses every
 * background download ([PauseDownloadsReceiver]); tapping it opens the app.
 *
 * Shown only if notifications are allowed, updated at most once a second (Android
 * drops faster updates), and removed by [dismiss] when the pass ends however it ends.
 * Plain notifications, unless the pass runs as a foreground service ([promoteIfAllowed])
 * or a user-initiated job, which show the same notification.
 */
internal class WorkNotification(private val context: Context, val id: Int, private val title: String) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var lastShown = 0L

    private val builder by lazy {
        // Before 0.1.1 only preview passes had a notification, on their own channel.
        manager.deleteNotificationChannel(OLD_PREVIEWS_CHANNEL)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Background work", NotificationManager.IMPORTANCE_LOW),
        )
        val pause =
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, PauseDownloadsReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val open =
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE)
            }
        Notification
            .Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Pause", pause).build())
    }

    fun show(progress: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastShown < 1_000 || !manager.areNotificationsEnabled()) return
        lastShown = now
        manager.notify(id, build(progress))
    }

    /** The notification itself, for a foreground service or a user-initiated job to show. */
    fun build(progress: String): Notification = builder.setContentText(progress).build()

    fun dismiss() = manager.cancel(id)

    companion object {
        const val PREVIEWS = 1
        const val INDEX = 2
        const val INDEX_NOW = 3
        const val PREVIEWS_NOW = 4
        private const val CHANNEL = "lightview.background"
        private const val OLD_PREVIEWS_CHANNEL = "lightview.previews"
    }
}

/**
 * The notifications' Pause action: records the pause and stops preview passes. It
 * writes the setting and cancels the work directly, without opening the engine's
 * databases, so it finishes well inside a broadcast's time limit. A running index
 * pass sees the setting through the engine and stops before its next file.
 */
class PauseDownloadsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SettingsStore(context.applicationContext).update { it.copy(downloadsPaused = true, pausedUntil = null) }
                PreviewWork.cancel(WorkManager.getInstance(context))
            } finally {
                pending.finish()
            }
        }
    }
}
