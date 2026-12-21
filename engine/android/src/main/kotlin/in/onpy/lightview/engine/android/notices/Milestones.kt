// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.app.Notification
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.backup.sync.state.Milestone

/**
 * Milestones are recorded in sync state, so a restart never tells one again. Posted while the app
 * is in front too: the engine doesn't know which page the app shows.
 */
internal class Milestones(private val context: Context) {
    fun reached(milestone: Milestone) {
        val title =
            when (milestone) {
                Milestone.CollectionsReady -> R.string.lv_milestone_collections_ready
                Milestone.ContentsRestored -> R.string.lv_milestone_contents_restored
                Milestone.BackedUp -> R.string.lv_milestone_backed_up
            }
        post(ID_REACHED + milestone.ordinal, builder(title, Notifications.open(context, null)))
    }

    fun deletedFromDrive() =
        post(
            ID_DELETED,
            builder(R.string.lv_milestone_deleted_from_drive, Notifications.open(context, NotificationTap.BACKUP)),
        )

    fun exported(path: String, uri: Uri, bytes: Long) {
        val send =
            Intent(Intent.ACTION_SEND)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // The grant travels with the clip, through the chooser to the app picked.
                .apply { clipData = ClipData.newRawUri(null, uri) }
        // Cancelled and made anew: an update would keep the last export's clip, and its grant.
        val share =
            PendingIntent.getActivity(
                context,
                ID_EXPORTED,
                Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
            )
        val folder = path.substringBeforeLast('/')
        val size = Formatter.formatShortFileSize(context, bytes)
        post(
            ID_EXPORTED,
            builder(R.string.lv_milestone_exported, Notifications.open(context, NotificationTap.BACKUP))
                .setContentText(context.getString(R.string.lv_milestone_exported_text, folder, size))
                .addAction(
                    Notification.Action.Builder(null, context.getString(R.string.lv_milestone_share), share).build(),
                ),
        )
    }

    fun restoredFromFile() =
        post(ID_FILE_RESTORED, builder(R.string.lv_milestone_restored_from_file, Notifications.open(context, null)))

    private fun builder(title: Int, tap: PendingIntent?): Notification.Builder =
        Notification
            .Builder(context, Notifications.DONE_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(title))
            .setContentIntent(tap)
            .setAutoCancel(true)

    private fun post(id: Int, builder: Notification.Builder) {
        Notifications.post(context, id, builder.build())
    }

    private companion object {
        // One ID each, so a milestone never replaces another; the same one replaces its last.
        const val ID_DELETED = Notifications.FIRST_MILESTONE + 1
        const val ID_EXPORTED = Notifications.FIRST_MILESTONE + 2
        const val ID_FILE_RESTORED = Notifications.FIRST_MILESTONE + 3
        const val ID_REACHED = Notifications.FIRST_MILESTONE + 4
    }
}
