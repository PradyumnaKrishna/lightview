// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.sync.SyncProblem

/**
 * What the user sees of sync outside the app beside background work's progress (one
 * notification, WorkNotification): a notification for a problem only they can fix,
 * posted once and removed once it is. A tap opens Settings › Backup and sync.
 *
 * Worded as the app's Backup and sync page words them: "sync" only for collections
 * (albums, favorites, archive and hidden), "backup" only for details and previews.
 */
internal class SyncNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /** Posts the notification [problem] calls for, unless already posted, or clears the last one. */
    fun problem(problem: SyncProblem?) {
        val text = problem?.let(::words)
        if (text == null) {
            manager.cancel(Notifications.SYNC_PROBLEM)
            prefs.edit().remove(POSTED).apply()
            return
        }
        if (prefs.getString(POSTED, null) == text.first) return
        // Remembered only once shown: while notifications are off, a later check tries again.
        val posted =
            Notifications.post(
                context,
                Notifications.SYNC_PROBLEM,
                Notification
                    .Builder(context, Notifications.problemsChannel(context))
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(text.first)
                    .setContentText(text.second)
                    .setStyle(Notification.BigTextStyle().bigText(text.second))
                    .setContentIntent(open())
                    .setAutoCancel(true)
                    .build(),
            )
        if (posted) prefs.edit().putString(POSTED, text.first).apply()
    }

    private fun words(problem: SyncProblem): Pair<String, String>? =
        when (problem) {
            SyncProblem.KeyChanged -> {
                "Sync was restarted on another device" to "Turn Sync collections off and on here."
            }

            is SyncProblem.Damaged -> {
                "Some sync data couldn't be read" to
                    "${problem.files} damaged ${if (problem.files == 1) "file was" else "files were"} skipped."
            }

            SyncProblem.DriveFull -> {
                "Google Drive is full" to "Free up space to keep syncing and backing up."
            }

            is SyncProblem.NeedsUpdate -> {
                "Update Light View on ${problem.device}" to "Sync waits until it is updated."
            }

            is SyncProblem.Rollback -> {
                "${problem.device}'s collections went back to an older state" to
                    "Nothing was undone here; newer changes from that device may be missing."
            }

            is SyncProblem.LibraryDeleted -> {
                (
                    problem.device?.let { "Sync data in Drive was deleted from $it" }
                        ?: "Light View's data in Drive was deleted"
                ) to
                    "Collections here stay. Turn Sync collections off and on to start again."
            }

            is SyncProblem.Unreachable -> {
                when (problem.error) {
                    // An expired sign-in is the library's too: its access alert asks once for both.
                    SourceError.AuthExpired -> {
                        null
                    }

                    SourceError.PermissionRevoked -> {
                        "Sync can't reach Drive" to "Turn Sync collections off and on to allow it."
                    }

                    else -> {
                        null
                    }
                }
            }
        }

    private fun open(): PendingIntent? = Notifications.open(context, NotificationTap.BACKUP)

    private companion object {
        const val PREFS = "sync_notifications"
        const val POSTED = "posted"
    }
}
