// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import `in`.onpy.lightview.engine.android.work.NotificationTap

internal object Notifications {
    const val WORK = 1

    const val ACCESS_ALERT = 2

    // 3, 6 and 7 were used by older builds.
    const val SYNC_PROBLEM = 4

    const val OWNER_TASK = 5

    const val FIRST_MILESTONE = 10

    const val FIRST_DOWNLOAD = 100

    const val WORK_CHANNEL = "lightview.work"
    const val PROBLEMS_CHANNEL = "lightview.problems"
    const val SYNC_CHANNEL = "lightview.sync"
    const val TRANSFERS_CHANNEL = "lightview.downloads"
    const val DONE_CHANNEL = "lightview.done"

    @Volatile private var created = false

    // Before the first notification: Android refuses a foreground service's notification on a
    // channel that doesn't exist.
    fun createChannels(context: Context) {
        if (created) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(
            listOf(
                // Default importance for the status bar icon, but silent: it updates for hours.
                NotificationChannel(WORK_CHANNEL, "Library updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                },
                NotificationChannel(PROBLEMS_CHANNEL, "Needs your attention", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(SYNC_CHANNEL, "Backup and restore", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(TRANSFERS_CHANNEL, "Transfers you start", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(DONE_CHANNEL, "Finished", NotificationManager.IMPORTANCE_LOW),
            ),
        )
        // Older builds' channel for backups to a file.
        manager.deleteNotificationChannel(OLD_BACKUPS)
        created = true
    }

    // False when not posted, so a poster that remembers what it posted doesn't remember this one.
    fun post(context: Context, id: Int, notification: Notification): Boolean {
        createChannels(context)
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(notification.channelId)?.importance == NotificationManager.IMPORTANCE_NONE) {
            return false
        }
        // Allowed a moment ago and taken back since: not posted, as when off.
        return try {
            manager.notify(id, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    // Each destination has its own request code, so one notification's tap never replaces another's.
    fun open(context: Context, destination: String?): PendingIntent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            if (destination != null) it.putExtra(NotificationTap.EXTRA, destination)
            PendingIntent.getActivity(
                context,
                destination?.hashCode() ?: 0,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

    private const val OLD_BACKUPS = "lightview.backups"
}
