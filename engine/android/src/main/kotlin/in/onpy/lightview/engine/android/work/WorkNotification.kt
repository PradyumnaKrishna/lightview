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
import `in`.onpy.lightview.engine.android.Notifications
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.pipeline.PipelineStatus
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.sync.IntentKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.NumberFormat

/**
 * The one notification for background work: titled by the running stage, with what is left
 * of it as counted when its slice began, and a bar without an end (a slice's own count would
 * restart at every slice).
 *
 * Each run (a worker, a job) holds its own handle; the notification shows while any handle
 * is open and goes when the last is [dismiss]ed. Foreground services and user-initiated
 * jobs show it under the same ID ([build]), and mark their handle [required].
 *
 * Analysis shows none: it is routine work the user didn't start, which photo apps keep out
 * of the shade, showing its progress in the app. Runs with a [required] handle never analyse
 * ([LightViewEngine.runInBackground]), but one waiting for its turn while another run analyses
 * must still show something: the generic title, with no count.
 *
 * Shown only if notifications are allowed, and updated at most once a second (Android
 * drops faster updates) unless the stage changed.
 */
internal class WorkNotification(private val context: Context) {
    val id = ID

    // It backs a foreground service or a user-initiated job, so Android requires it.
    @Volatile
    var required = false

    init {
        synchronized(open) { open += this }
    }

    fun show(status: PipelineStatus) {
        val running = status.running ?: return
        val (changed, hidden) =
            synchronized(open) {
                if (this !in open) return
                (shown?.running != running).also { shown = status } to
                    (running == StageId.Analysis && open.none { it.required })
            }
        if (hidden) {
            if (changed) manager().cancel(ID)
            return
        }
        post(force = changed)
    }

    fun build(): Notification = notification()

    fun dismiss() {
        val gone =
            synchronized(open) {
                if (!open.remove(this)) return
                if (open.isEmpty()) shown = null
                open.isEmpty() || (shown?.running == StageId.Analysis && open.none { it.required })
            }
        if (gone) manager().cancel(ID)
    }

    private fun post(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        synchronized(open) {
            if (!force && now - lastShown < 1_000) return
            lastShown = now
        }
        Notifications.post(context, ID, notification())
    }

    private fun manager() = context.getSystemService(NotificationManager::class.java)

    private fun title(stage: StageId): String? =
        when (stage) {
            StageId.Keys -> {
                "Checking the library's keys"
            }

            StageId.Choices -> {
                "Syncing collections"
            }

            StageId.Walk -> {
                "Checking your folders"
            }

            StageId.FetchDetails -> {
                "Getting details from your backup"
            }

            StageId.FetchPreviews -> {
                "Getting previews from your backup"
            }

            StageId.Details -> {
                "Reading details"
            }

            StageId.Local -> {
                "Making thumbnails"
            }

            StageId.Previews -> {
                "Downloading previews"
            }

            StageId.Upload -> {
                "Backing up details and previews"
            }

            StageId.Copy -> {
                "Saving a restore point"
            }

            StageId.Analysis -> {
                null
            }
        }

    private fun notification(): Notification {
        val status = synchronized(open) { shown }
        val deleting =
            status?.intents?.firstOrNull { it.kind == IntentKind.DeleteAll }?.takeIf { status.running == StageId.Keys }
        val heading =
            when {
                deleting != null -> "Deleting Light View data in Drive"
                else -> status?.running?.let(::title) ?: "Updating your library"
            }
        val left =
            when {
                deleting != null -> deleting.left
                else -> status?.runningLeft?.takeIf { status.running != StageId.Analysis }
            }
        val builder = builder(context).setContentTitle(heading).setProgress(0, 0, true)
        left?.let { builder.setContentText("${NumberFormat.getIntegerInstance().format(it)} left") }
        return builder.build()
    }

    companion object {
        const val ID = Notifications.WORK

        private const val CHANNEL = "lightview.work"

        private val open = LinkedHashSet<WorkNotification>()
        private var lastShown = 0L

        private var shown: PipelineStatus? = null

        /** The tap and Pause intents, made with the channel on first use. */
        @Volatile private var intents: Pair<PendingIntent?, PendingIntent>? = null

        // Left by a process that died mid-run; nothing else would remove it until a later run ends.
        fun clearLeftOver(context: Context) {
            synchronized(open) {
                if (open.isEmpty()) context.getSystemService(NotificationManager::class.java).cancel(ID)
            }
        }

        // A fresh builder each time: build() hands out the builder's own notification, so a shared
        // builder let a run change it while the foreground service parcelled it ("Duplicate key in ArrayMap").
        private fun builder(context: Context): Notification.Builder {
            val (open, pause) =
                intents ?: synchronized(this) { intents ?: setUp(context.applicationContext).also { intents = it } }
            return Notification
                .Builder(context.applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, "Pause", pause).build())
        }

        private fun setUp(context: Context): Pair<PendingIntent?, PendingIntent> {
            val manager = context.getSystemService(NotificationManager::class.java)
            // Default importance for the status bar icon, but silent: it updates for hours.
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Library updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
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
            val open = Notifications.open(context, NotificationTap.ACTIVITY)
            return open to pause
        }
    }
}

object NotificationTap {
    const val EXTRA = "in.onpy.lightview.open"

    const val ACTIVITY = "activity"

    const val HEALTH = "health"

    const val BACKUP = "backup"
}

// Off the main thread: building the engine opens the databases.
class PauseDownloadsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                context.applicationContext.startedEngine().updateSettings {
                    it.copy(downloadsPaused = true, pausedUntil = null)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
