// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.SystemClock
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.source.SourceError
import java.util.concurrent.ConcurrentHashMap

/**
 * What the user sees of sync outside the app: a quiet progress notification while a long
 * run goes (the first on a large library), one for choices and one for copies, which may
 * overlap; and a notification for a problem only they can fix, posted once and removed
 * once it is. Short, routine runs show nothing. A tap opens Settings › Backup.
 */
internal class SyncNotifications(private val context: Context) {
    /** The two kinds of run, each with its notification. */
    enum class Run(val id: Int, val title: String) {
        Choices(Notifications.SYNC_PROGRESS, "Syncing your library"),
        Copies(Notifications.COPY_PROGRESS, "Backing up to Drive"),
    }

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** When each run's notification was last updated. */
    private val shownAt = ConcurrentHashMap<Run, Long>()

    /**
     * Shows [run]'s [progress] when the run is long enough to notice, at most once a second
     * (Android drops faster updates anyway); null ends it.
     */
    fun progress(run: Run, progress: SyncProgress?) {
        if (progress == null || progress.total < LONG_RUN) {
            manager.cancel(run.id)
            shownAt.remove(run)
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (progress.done < progress.total && now - (shownAt[run] ?: 0L) < SHOW_EVERY_MS) return
        shownAt[run] = now
        manager.notify(
            run.id,
            Notification
                .Builder(context, Notifications.syncChannel(context))
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(run.title)
                .setContentText("${progress.done} of ${progress.total}")
                .setProgress(progress.total, progress.done, false)
                .setOnlyAlertOnce(true)
                .setContentIntent(open())
                .build(),
        )
    }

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
                "Recovery key changed on another device" to "Enter it here to keep backing up."
            }

            SyncProblem.KeyChanged -> {
                "Sync key replaced on another device" to "Turn Sync this device off and on to keep syncing."
            }

            is SyncProblem.Damaged -> {
                "Some synced data couldn't be read" to
                    "${problem.files} damaged ${if (problem.files == 1) "file was" else "files were"} skipped."
            }

            SyncProblem.DriveFull -> {
                "Google Drive is full" to "Free up space to keep syncing."
            }

            is SyncProblem.Unreachable -> {
                when (problem.error) {
                    // An expired sign-in is the library's too: its access alert asks once for both.
                    SourceError.AuthExpired -> {
                        null
                    }

                    SourceError.PermissionRevoked -> {
                        "Sync can't reach Drive" to "Turn Sync this device off and on to allow it again."
                    }

                    else -> {
                        null
                    }
                }
            }
        }

    private fun open(): PendingIntent? = Notifications.open(context, NotificationTap.BACKUP)

    private companion object {
        const val SHOW_EVERY_MS = 1_000L
        const val PREFS = "sync_notifications"
        const val POSTED = "posted"

        /** Files to read that make a run long enough to show. */
        const val LONG_RUN = 30
    }
}
