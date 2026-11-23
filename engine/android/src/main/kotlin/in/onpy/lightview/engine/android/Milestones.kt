// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.Notification
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import `in`.onpy.lightview.engine.android.work.NotificationTap
import `in`.onpy.lightview.engine.sync.Milestone
import `in`.onpy.lightview.engine.sync.SyncStore

/**
 * Milestones are recorded in sync state, so a restart never tells one again. Posted while the app
 * is in front too: the engine doesn't know which page the app shows.
 */
internal class Milestones(private val context: Context, private val known: SyncStore) {
    /** Library [library] reached [milestone]: told the first time only; true then. */
    fun reached(library: String, milestone: Milestone): Boolean {
        if (!known.reached(library, milestone)) return false
        tell(milestone)
        return true
    }

    /**
     * A run that fetches content ended in library [library] ([SyncStore.fetchedContents]):
     * [Milestone.ContentsRestored] is told if this reached it after content was fetched.
     */
    fun fetchedContents(library: String, fetched: Boolean, complete: () -> Boolean) {
        if (known.fetchedContents(library, fetched, complete)) tell(Milestone.ContentsRestored)
    }

    private fun tell(milestone: Milestone) {
        val title =
            when (milestone) {
                Milestone.CollectionsReady -> "Collections are ready on this phone"
                Milestone.ContentsRestored -> "Details and previews restored from your backup"
                Milestone.BackedUp -> "Details and previews are backed up"
            }
        post(ID_REACHED + milestone.ordinal, builder(title, Notifications.open(context, null)))
    }

    fun deletedFromDrive() =
        post(
            ID_DELETED,
            builder("Light View data deleted from Drive", Notifications.open(context, NotificationTap.BACKUP)),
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
        post(
            ID_EXPORTED,
            builder("Backup exported", Notifications.open(context, NotificationTap.BACKUP))
                .setContentText("In $folder · ${Formatter.formatShortFileSize(context, bytes)}")
                .addAction(Notification.Action.Builder(null, "Share", share).build()),
        )
    }

    fun restoredFromFile() = post(ID_FILE_RESTORED, builder("Restored from a file", Notifications.open(context, null)))

    private fun builder(title: String, tap: PendingIntent?): Notification.Builder =
        Notification
            .Builder(context, Notifications.doneChannel(context))
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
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
