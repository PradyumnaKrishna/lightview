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
        private const val CHANNEL = "lightview.work"

        /** Channels of earlier versions: previews alone before 0.1.1, then all work, at low importance. */
        private val OLD_CHANNELS = listOf("lightview.previews", "lightview.background")

        /** Handles open in this process. */
        private val open = LinkedHashSet<WorkNotification>()
        private var lastShown = 0L

        /** The tap and Pause intents, made with the channel on first use. */
        @Volatile private var intents: Pair<PendingIntent?, PendingIntent>? = null

        /**
         * A fresh builder for each notification: [Notification.Builder.build] hands out
         * the builder's own notification, so one builder shared between threads let a
         * pass change a notification while the foreground service was parcelling it
         * ("Duplicate key in ArrayMap", a crash).
         */
        private fun builder(context: Context): Notification.Builder {
            val (open, pause) =
                intents ?: synchronized(this) { intents ?: setUp(context.applicationContext).also { intents = it } }
            return Notification
                .Builder(context.applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Working on your library")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, "Pause", pause).build())
        }

        /** Creates the channel (retiring earlier versions' channel and IDs) and returns the tap and Pause intents. */
        private fun setUp(context: Context): Pair<PendingIntent?, PendingIntent> {
            val manager = context.getSystemService(NotificationManager::class.java)
            // Until 0.1.2 each kind of work had its own notification. A channel's importance
            // cannot be raised once made, so the low one (shown only among silent
            // notifications, without a status bar icon) gave way to a new channel.
            OLD_CHANNELS.forEach(manager::deleteNotificationChannel)
            OLD_IDS.forEach(manager::cancel)
            // Default importance for the status bar icon, but silent: it updates for hours.
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Background work", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                },
            )
            val pause =
                PendingIntent.getBroadcast(
                    context,
                    0,
                    Intent(context, PauseDownloadsReceiver::class.java),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            val open =
                // A tap opens the Activity page, which says what the work is doing.
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                    it.putExtra(NotificationTap.EXTRA, NotificationTap.ACTIVITY)
                    PendingIntent.getActivity(
                        context,
                        0,
                        it,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                }
            return open to pause
        }
    }
}

/** What a tap on the work notification asks the app to open: an extra on its launch intent. */
object NotificationTap {
    const val EXTRA = "in.onpy.lightview.open"

    /** The Activity page, which says what the work is doing. */
    const val ACTIVITY = "activity"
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
