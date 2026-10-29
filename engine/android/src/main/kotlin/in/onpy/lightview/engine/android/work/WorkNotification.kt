// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The one notification for all background work: a line per kind of work in progress
 * (indexing, previews), a **Pause** action that pauses every background download
 * ([PauseDownloadsReceiver]), and a tap that opens the app.
 *
 * Each pass, job or foreground service holds its own handle; the notification shows
 * while any handle is open and goes when the last is [dismiss]ed, so passes that
 * overlap (a background pass and an "Index now" job, say) share it instead of each
 * posting their own. Foreground services and user-initiated jobs show it under the
 * same ID ([build]).
 *
 * Shown only if notifications are allowed, and updated at most once a second
 * (Android drops faster updates) unless which work is running changed.
 */
internal class WorkNotification(private val context: Context, private val part: Part) {
    /** The kinds of work, in the order their lines are shown. */
    enum class Part { Index, Previews }

    val id = ID

    /** This handle's latest progress line; null until it has one. */
    @Volatile private var line: String? = null

    init {
        synchronized(open) { open += this }
    }

    /** Shows [progress] as this work's line. */
    fun show(progress: String) {
        line = progress
        post(force = false)
    }

    /** The notification with [progress] as this work's line, for a foreground service or a job to show. */
    fun build(progress: String): Notification {
        line = progress
        return notification()
    }

    /** This work ended: its line goes, and the notification with it once no work is left. */
    fun dismiss() {
        val last = synchronized(open) { open.remove(this) && open.isEmpty() }
        if (last) manager().cancel(ID) else post(force = true)
    }

    private fun post(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val manager = manager()
        if (!manager.areNotificationsEnabled()) return
        synchronized(open) {
            if (!force && now - lastShown < 1_000) return
            lastShown = now
        }
        manager.notify(ID, notification())
    }

    private fun manager() = context.getSystemService(NotificationManager::class.java)

    /** One line per kind of work in progress, the newest handle's line for each. */
    private fun notification(): Notification {
        val lines =
            synchronized(open) { open.toList() }
                .groupBy { it.part }
                .toSortedMap()
                .mapNotNull { (_, handles) -> handles.lastOrNull { it.line != null }?.line }
        return builder(context)
            .setContentText(lines.joinToString(" · "))
            .setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n")))
            .build()
    }

    companion object {
        /** The notification's ID, shared by every pass, job and foreground service. */
        const val ID = 1

        /** IDs earlier versions gave index, "Index now" and "Download previews now" notifications. */
        private val OLD_IDS = listOf(2, 3, 4)
        private const val CHANNEL = "lightview.background"
        private const val OLD_PREVIEWS_CHANNEL = "lightview.previews"

        /** Handles open in this process. */
        private val open = LinkedHashSet<WorkNotification>()
        private var lastShown = 0L

        @Volatile private var shared: Notification.Builder? = null

        private fun builder(context: Context): Notification.Builder =
            shared ?: synchronized(this) { shared ?: create(context.applicationContext).also { shared = it } }

        private fun create(context: Context): Notification.Builder {
            val manager = context.getSystemService(NotificationManager::class.java)
            // Before 0.1.1 only preview passes had a notification, on their own channel;
            // until 0.1.2 each kind of work had its own notification.
            manager.deleteNotificationChannel(OLD_PREVIEWS_CHANNEL)
            OLD_IDS.forEach(manager::cancel)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Background work", NotificationManager.IMPORTANCE_LOW),
            )
            val pause =
                PendingIntent.getBroadcast(
                    context,
                    0,
                    Intent(context, PauseDownloadsReceiver::class.java),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            val open =
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                    PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE)
                }
            return Notification
                .Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Working on your library")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, "Pause", pause).build())
        }
    }
}

/**
 * The notifications' Pause action: records the pause and stops preview passes. It
 * writes the setting and cancels the work directly, without opening the engine's
 * databases, so it finishes well inside a broadcast's time limit. A running index
 * pass sees the setting through the engine and stops before its next file.
 */
class PauseDownloadsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SettingsStore(context.applicationContext).update { it.copy(downloadsPaused = true, pausedUntil = null) }
                PreviewWork.cancel(WorkManager.getInstance(context))
            } finally {
                pending.finish()
            }
        }
    }
}
