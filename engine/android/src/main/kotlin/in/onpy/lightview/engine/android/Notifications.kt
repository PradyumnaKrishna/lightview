// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import `in`.onpy.lightview.engine.android.work.NotificationTap

/**
 * What the engine's notifications share: their fixed IDs (one place, so none collide), the
 * "Problems that need you" channel, and the tap that opens the app at a page.
 */
internal object Notifications {
    const val WORK = 1

    const val ACCESS_ALERT = 2

    /** A long sync's progress, and a sync problem (SyncNotifications). */
    const val SYNC_PROGRESS = 3
    const val SYNC_PROBLEM = 4

    const val OWNER_TASK = 5

    const val FIRST_DOWNLOAD = 100

    /** Problems only the user can fix, from the library and from sync alike. */
    fun problemsChannel(context: Context): String {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(PROBLEMS, "Problems that need you", NotificationManager.IMPORTANCE_DEFAULT),
        )
        return PROBLEMS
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
}
