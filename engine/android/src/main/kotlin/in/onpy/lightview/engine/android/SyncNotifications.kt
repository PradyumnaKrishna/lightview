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
 * posted once and removed once it is. A tap opens Settings › Backup.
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
        manager.notify(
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
        prefs.edit().putString(POSTED, text.first).apply()
    }

    private fun words(problem: SyncProblem): Pair<String, String>? =
        when (problem) {
            SyncProblem.PassphraseChanged -> {
                "Recovery key changed on another device" to "Enter the new key here."
            }

            SyncProblem.KeyChanged -> {
                "Backup was restarted on another device" to "Turn Back up to Drive off and on."
            }

            is SyncProblem.Damaged -> {
                "Some backup data couldn't be read" to
                    "${problem.files} damaged ${if (problem.files == 1) "file was" else "files were"} skipped."
            }

            SyncProblem.DriveFull -> {
                "Google Drive is full" to "Free up space to keep backing up."
            }

            is SyncProblem.NeedsUpdate -> {
                "Update Light View on ${problem.device}" to "Backups to Drive wait until it is updated."
            }

            is SyncProblem.Rollback -> {
                "${problem.device}'s backup went back" to
                    "Nothing was undone here; newer changes from that device may be missing."
            }

            is SyncProblem.LibraryDeleted -> {
                "Backup in Drive was deleted${problem.device?.let { " from $it" }.orEmpty()}" to
                    "Albums and favorites here stay. Turn Back up to Drive off and on to start again."
            }

            SyncProblem.LibraryGone -> {
                "Light View's data in Drive is gone" to
                    "Nothing was changed here. Turn Back up to Drive off and on to start again."
            }

            is SyncProblem.Unreachable -> {
                when (problem.error) {
                    // An expired sign-in is the library's too: its access alert asks once for both.
                    SourceError.AuthExpired -> {
                        null
                    }

                    SourceError.PermissionRevoked -> {
                        "Backup can't reach Drive" to "Turn Back up to Drive off and on to allow it."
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
