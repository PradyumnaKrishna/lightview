// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.backup.sync.SyncNotices
import `in`.onpy.lightview.engine.backup.sync.SyncProblem
import `in`.onpy.lightview.engine.backup.sync.state.Milestone
import `in`.onpy.lightview.engine.source.SourceError

internal class SyncNotifications(private val context: Context, private val finished: Milestones) : SyncNotices {
    private val posted = PostedOnce(context, "sync_notifications", Notifications.SYNC_PROBLEM)

    override fun problem(problem: SyncProblem?) {
        val text = problem?.let(::words) ?: return posted.clear()
        // A changed count is the same problem. Older builds stored the title, so it is the same one too.
        // shownAs is in the current language: it must go before the first translation ships.
        val key = if (problem is SyncProblem.Damaged) "damaged" else problem.wire
        posted.post(key, shownAs = text.first) {
            Notification
                .Builder(context, Notifications.PROBLEMS_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(text.first)
                .setContentText(text.second)
                .setStyle(Notification.BigTextStyle().bigText(text.second))
                .setContentIntent(open())
                .setAutoCancel(true)
                .build()
        }
    }

    override fun reached(milestone: Milestone) = finished.reached(milestone)

    override fun deletedFromDrive() = finished.deletedFromDrive()

    private fun words(problem: SyncProblem): Pair<String, String>? =
        when (problem) {
            SyncProblem.KeyChanged -> {
                context.getString(R.string.lv_sync_problem_key_changed_title) to
                    context.getString(R.string.lv_sync_problem_key_changed_text)
            }

            is SyncProblem.Damaged -> {
                context.getString(R.string.lv_sync_problem_damaged_title) to
                    context.plural(R.plurals.lv_sync_problem_damaged_text, problem.files)
            }

            SyncProblem.DriveFull -> {
                context.getString(R.string.lv_sync_problem_drive_full_title) to
                    context.getString(R.string.lv_sync_problem_drive_full_text)
            }

            is SyncProblem.NeedsUpdate -> {
                context.getString(R.string.lv_sync_problem_needs_update_title, problem.device) to
                    context.getString(R.string.lv_sync_problem_needs_update_text)
            }

            is SyncProblem.Rollback -> {
                context.getString(R.string.lv_sync_problem_rollback_title, problem.device) to
                    context.getString(R.string.lv_sync_problem_rollback_text)
            }

            is SyncProblem.LibraryDeleted -> {
                (
                    problem.device?.let { context.getString(R.string.lv_sync_problem_library_deleted_by_title, it) }
                        ?: context.getString(R.string.lv_sync_problem_library_deleted_title)
                ) to context.getString(R.string.lv_sync_problem_library_deleted_text)
            }

            is SyncProblem.Unreachable -> {
                when (problem.error) {
                    // An expired sign-in is the library's too: its access alert asks once for both.
                    SourceError.AuthExpired -> {
                        null
                    }

                    SourceError.PermissionRevoked -> {
                        context.getString(R.string.lv_sync_problem_unreachable_title) to
                            context.getString(R.string.lv_sync_problem_unreachable_text)
                    }

                    else -> {
                        null
                    }
                }
            }
        }

    private fun open(): PendingIntent? = Notifications.open(context, NotificationTap.BACKUP)
}
