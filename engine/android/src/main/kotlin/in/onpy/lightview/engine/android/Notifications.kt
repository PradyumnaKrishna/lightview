// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import `in`.onpy.lightview.engine.android.work.NotificationTap

/**
 * What the engine's notifications share: their fixed IDs (one place, so none collide), their
 * channels but background work's, and the tap that opens the app at a page.
 *
 * Channels, each named for what the user gets in it:
 * - Library updates: background work's progress (WorkNotification);
 * - Backup and restore ([syncChannel]): backups to a file and restores;
 * - Transfers you start ([transfersChannel]): an original opened, shared or saved;
 * - Needs your attention ([problemsChannel]): what only the user can fix;
 * - Finished ([doneChannel]): a milestone, told once (Milestones).
 *
 * Every notification goes through [post], which posts nothing the user turned off.
 */
internal object Notifications {
    const val WORK = 1

    const val ACCESS_ALERT = 2

    // 3 and 6 were used by older builds.
    const val SYNC_PROBLEM = 4

    const val OWNER_TASK = 5

    const val FIRST_MILESTONE = 10

    const val FIRST_DOWNLOAD = 100

    /** Problems only the user can fix, from the library and from sync alike. */
    fun problemsChannel(context: Context): String =
        channel(context, PROBLEMS, "Needs your attention", NotificationManager.IMPORTANCE_DEFAULT)

    /** Sync, its copies, and backups to a file and restores: quiet, as they run for minutes. */
    fun syncChannel(context: Context): String {
        // Backups to a file had a channel of their own, now merged into this one; deleted once
        // a process (deleting a channel that is already gone does nothing).
        if (!backupsMerged) {
            context.getSystemService(NotificationManager::class.java).deleteNotificationChannel(OLD_BACKUPS)
            backupsMerged = true
        }
        return channel(context, SYNC, "Backup and restore", NotificationManager.IMPORTANCE_LOW)
    }

    @Volatile private var backupsMerged = false

    /** Originals the user opens, shares or saves (OwnerDownloads). */
    fun transfersChannel(context: Context): String =
        channel(context, TRANSFERS, "Transfers you start", NotificationManager.IMPORTANCE_LOW)

    /** Milestones, each told once (Milestones): quiet, and dismissible. */
    fun doneChannel(context: Context): String = channel(context, DONE, "Finished", NotificationManager.IMPORTANCE_LOW)

    // False when not posted, so a poster that remembers what it posted doesn't remember this one.
    fun post(context: Context, id: Int, notification: Notification): Boolean {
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

    /** Creates or renames channel [id]; its ID stays, so the user's choices for it stay too. */
    private fun channel(context: Context, id: String, name: String, importance: Int): String {
        context
            .getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(id, name, importance))
        return id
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

    private const val PROBLEMS = "lightview.problems"
    private const val SYNC = "lightview.sync"
    private const val TRANSFERS = "lightview.downloads"
    private const val DONE = "lightview.done"
    private const val OLD_BACKUPS = "lightview.backups"
}
