// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.SystemClock
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.source.SourceError

/**
 * What the user sees of keeping choices the same on their devices outside the app: a
 * quiet progress notification while a long sync runs (the first on a large library), and
 * a notification for a problem only they can fix, posted once and removed once it is.
 * Short, routine syncs show nothing. A tap opens Settings › Backup.
 */
internal class SyncNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile private var shownAt = 0L

    /**
     * Shows [progress] when the run is long enough to notice, at most once a second (Android
     * drops faster updates anyway); null ends it.
     */
    fun progress(progress: SyncProgress?) {
        if (progress == null || progress.total < LONG_RUN) {
            manager.cancel(Notifications.SYNC_PROGRESS)
            shownAt = 0
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (progress.done < progress.total && now - shownAt < SHOW_EVERY_MS) return
        shownAt = now
        manager.notify(
            Notifications.SYNC_PROGRESS,
            Notification
                .Builder(context, quiet)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Updating your choices from your other devices")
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
                "Your backup passphrase was changed on another device" to
                    "Enter the new one on this phone to keep it the one you see and back up with."
            }

            SyncProblem.KeyChanged -> {
                "This phone no longer gets your other devices' choices" to
                    "Another device replaced the key. Turn Same choices on all your devices off and on, then enter your passphrase."
            }

            is SyncProblem.Damaged -> {
                "Some of your saved choices couldn't be read" to
                    "${problem.files} files in your Drive were damaged and were skipped."
            }

            SyncProblem.DriveFull -> {
                "Your Google Drive is full" to "Your devices won't share changes or backups until there is space in it."
            }

            is SyncProblem.Unreachable -> {
                when (problem.error) {
                    SourceError.AuthExpired, SourceError.PermissionRevoked -> {
                        "Sign in to Google Drive again" to "Your devices won't share choice changes until you do."
                    }

                    else -> {
                        null
                    }
                }
            }
        }

    private fun open(): PendingIntent? = Notifications.open(context, NotificationTap.BACKUP)

    /** The quiet channel, created once. */
    private val quiet: String by lazy {
        manager.createNotificationChannel(NotificationChannel(QUIET, "Syncing", NotificationManager.IMPORTANCE_LOW))
        QUIET
    }

    private companion object {
        const val QUIET = "lightview.sync"
        const val SHOW_EVERY_MS = 1_000L
        const val PREFS = "sync_notifications"
        const val POSTED = "posted"

        /** Files to read that make a run long enough to show. */
        const val LONG_RUN = 30
    }
}
