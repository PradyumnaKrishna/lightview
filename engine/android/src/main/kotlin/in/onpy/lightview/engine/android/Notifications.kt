// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import `in`.onpy.lightview.engine.android.work.NotificationTap

/**
 * What the engine's notifications share: their fixed IDs (one place, so none collide), their
 * channels but background work's, and the tap that opens the app at a page.
 *
 * Channels, each named for what the user gets in it:
 * - Library updates: background work's progress (WorkNotification);
 * - Sync and backup ([syncChannel]): sync's and copies' progress, and backups to a file;
 * - Transfers you start ([transfersChannel]): an original opened, shared or saved;
 * - Needs your attention ([problemsChannel]): what only the user can fix.
 */
internal object Notifications {
    const val WORK = 1

    const val ACCESS_ALERT = 2

    /** A long sync's progress, and a sync problem (SyncNotifications). */
    const val SYNC_PROGRESS = 3
    const val SYNC_PROBLEM = 4

    const val OWNER_TASK = 5

    /** A long run of copies' progress (SyncNotifications). */
    const val COPY_PROGRESS = 6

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
        return channel(context, SYNC, "Sync and backup", NotificationManager.IMPORTANCE_LOW)
    }

    @Volatile private var backupsMerged = false

    /** Originals the user opens, shares or saves (OwnerDownloads). */
    fun transfersChannel(context: Context): String =
        channel(context, TRANSFERS, "Transfers you start", NotificationManager.IMPORTANCE_LOW)

    /** Creates or renames channel [id]; its ID stays, so the user's choices for it stay too. */
    private fun channel(context: Context, id: String, name: String, importance: Int): String {
        context
            .getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(id, name, importance))
        return id
    }

    /**
     * Opens the app at [destination] (a [NotificationTap] value); each destination has its
     * own request code, so one notification's tap never replaces another's.
     */
    fun open(context: Context, destination: String): PendingIntent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            it.putExtra(NotificationTap.EXTRA, destination)
            PendingIntent.getActivity(
                context,
                destination.hashCode(),
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

    private const val PROBLEMS = "lightview.problems"
    private const val SYNC = "lightview.sync"
    private const val TRANSFERS = "lightview.downloads"
    private const val OLD_BACKUPS = "lightview.backups"
}
