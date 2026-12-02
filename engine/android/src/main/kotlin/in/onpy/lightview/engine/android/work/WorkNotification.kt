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
 * The one notification for background work: titled by the pipeline's running stage, naming
 * sync (collections) and backup (details and previews) apart ("Syncing collections",
 * "Backing up details and previews"; the Keys stage deleting Light View's data in Drive
 * says that, with its intent's count), with what is left of its work ("1,160 left", as the stage counted it when its slice began) and a bar
 * without an end (a slice's own count restarted at every slice), a **Pause** action that pauses all background work
 * ([PauseDownloadsReceiver]), and a tap that opens the app.
 *
 * Each run (a worker, a job) holds its own handle; the notification shows while any handle
 * is open and goes when the last is [dismiss]ed. Foreground services and user-initiated
 * jobs show it under the same ID ([build]), and mark their handle [required].
 *
 * Analysis shows none unless a handle is [required]: it is routine work the user didn't start,
 * which photo apps keep out of the shade, showing its progress in the app. A required one says
 * "Analysing photos" with no count.
 *
 * Shown only if notifications are allowed, and updated at most once a second (Android
 * drops faster updates) unless the stage changed.
 */
internal class WorkNotification(private val context: Context) {
    val id = ID

    /** Whether Android requires this run's notification: it backs a foreground service or a user-initiated job. */
    @Volatile
    var required = false

    init {
        synchronized(open) { open += this }
    }

    /** Shows [status]: the running stage and what is left of it; nothing once this handle is dismissed. */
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

    /** The notification as it shows now, for a foreground service or a job to show. */
    fun build(): Notification = notification()

    /** This run ended: the notification goes once no run is left. */
    fun dismiss() {
        val last =
            synchronized(open) {
                (open.remove(this) && open.isEmpty()).also { if (it) shown = null }
            }
        if (last) manager().cancel(ID)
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

    /**
     * What the notification says while [stage] runs. Collections (albums, favorites, archive
     * and hidden) sync; details and previews are backed up: neither is called the other.
     */
    private fun title(stage: StageId): String =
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
                "Analysing photos"
            }
        }

    private fun notification(): Notification {
        val status = synchronized(open) { shown }
        val deleting =
            status?.intents?.firstOrNull { it.kind == IntentKind.DeleteAll }?.takeIf {
                status.running ==
                    StageId.Keys
            }
        val builder =
            builder(context)
                .setContentTitle(
                    if (deleting !=
                        null
                    ) {
                        "Deleting Light View data in Drive"
                    } else {
                        status?.running?.let(::title)
                            ?: "Updating your library"
                    },
                ).setProgress(0, 0, true)
        (
            if (deleting !=
                null
            ) {
                deleting.left
            } else {
                status?.runningLeft?.takeIf { status.running != StageId.Analysis }
            }
        )?.let {
            builder.setContentText("${NumberFormat.getIntegerInstance().format(it)} left")
        }
        return builder.build()
    }

    companion object {
        /** The notification's ID, shared by every run, job and foreground service. */
        const val ID = Notifications.WORK

        private const val CHANNEL = "lightview.work"

        /** Handles open in this process. */
        private val open = LinkedHashSet<WorkNotification>()
        private var lastShown = 0L

        /** The status shown: its running stage, and what is left of it. */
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

        /** Creates the channel and returns the tap and Pause intents. */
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
            // A tap opens the Activity page, which says what the work is doing.
            val open = Notifications.open(context, NotificationTap.ACTIVITY)
            return open to pause
        }
    }
}

/** What a tap on the work notification asks the app to open: an extra on its launch intent. */
object NotificationTap {
    const val EXTRA = "in.onpy.lightview.open"

    /** The Activity page, which says what the work is doing. */
    const val ACTIVITY = "activity"

    /** Library health, where the user signs in again or reconnects a folder. */
    const val HEALTH = "health"

    /** Settings › Backup and sync, where syncing collections and backing up are managed. */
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
