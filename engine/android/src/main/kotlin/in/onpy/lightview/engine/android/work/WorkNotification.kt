// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.notices.Notifications
import `in`.onpy.lightview.engine.android.notices.plural
import `in`.onpy.lightview.engine.android.runAsync
import `in`.onpy.lightview.engine.android.startedEngine
import `in`.onpy.lightview.engine.backup.sync.state.IntentKind
import `in`.onpy.lightview.engine.backup.sync.state.IntentState
import `in`.onpy.lightview.engine.work.PipelineStatus
import `in`.onpy.lightview.engine.work.StageId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlin.time.Duration.Companion.seconds

/**
 * Its bar has no end, as a slice's own count would restart at every slice. Each run holds its own
 * handle; the notification goes when the last is dismissed. Analysis, tidy, and derive with no
 * thumbnails to make show none: they are routine local work the user didn't start.
 */
internal class WorkNotification(private val context: Context) {
    val id = ID

    // It backs a user-initiated job, so Android requires it.
    @Volatile
    var required = false

    init {
        synchronized(open) { open += this }
    }

    fun show(status: PipelineStatus) {
        val running = status.running ?: return
        val (force, hidden, wasPosted) =
            synchronized(open) {
                if (this !in open) return
                val changed = shown?.running != running
                shown = status
                val hide = silent(status) && open.none { it.required }
                val prev = posted
                posted = !hide
                Triple(changed || !prev, hide, prev)
            }
        if (hidden) {
            if (wasPosted) manager().cancel(ID)
            return
        }
        post(force = force)
    }

    fun build(): Notification {
        val status = synchronized(open) { shown }
        // A status exists only once the engine has run, so this never builds it.
        val deleting =
            if (status?.running == StageId.Keys) {
                context.engine.sync.intents.value
                    .firstOrNull { it.kind == IntentKind.DeleteAll }
            } else {
                null
            }
        return notification(status, deleting)
    }

    fun dismiss() {
        val gone =
            synchronized(open) {
                if (!open.remove(this)) return
                if (open.isEmpty()) shown = null
                val hide = open.isEmpty() || (shown?.let(::silent) == true && open.none { it.required })
                if (hide) posted = false
                hide
            }
        if (gone) manager().cancel(ID)
    }

    private fun post(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        synchronized(open) {
            if (!force && now - lastShown < 1_000) return
            lastShown = now
        }
        Notifications.post(context, ID, build())
    }

    private fun manager() = context.getSystemService(NotificationManager::class.java)

    private fun title(stage: StageId): Int? =
        when (stage) {
            StageId.Keys -> {
                R.string.lv_work_stage_keys
            }

            StageId.Choices, StageId.Copy -> {
                R.string.lv_work_stage_sync
            }

            StageId.Walk -> {
                R.string.lv_work_stage_walk
            }

            StageId.FetchDetails -> {
                R.string.lv_work_stage_fetch_details
            }

            StageId.FetchPreviews -> {
                R.string.lv_work_stage_fetch_previews
            }

            StageId.Details -> {
                R.string.lv_work_stage_details
            }

            StageId.Derive -> {
                R.string.lv_work_stage_derive
            }

            StageId.Previews -> {
                R.string.lv_work_stage_previews
            }

            StageId.Upload -> {
                R.string.lv_work_stage_upload
            }

            StageId.Analysis -> {
                null
            }

            StageId.Tidy -> {
                R.string.lv_work_stage_tidy
            }
        }

    internal fun notification(status: PipelineStatus?, deleting: IntentState?): Notification {
        val heading =
            when {
                deleting != null -> R.string.lv_work_deleting_drive_data
                else -> status?.running?.let(::title) ?: R.string.lv_work_updating
            }
        val left =
            when {
                deleting != null -> status?.runningLeft?.takeIf { it > 0 } ?: deleting.left
                else -> status?.runningLeft?.takeIf { it > 0 && status.running != StageId.Analysis }
            }
        val builder = builder(context).setContentTitle(context.getString(heading)).setProgress(0, 0, true)
        left?.let { builder.setContentText(context.plural(R.plurals.lv_work_left, it)) }
        return builder.build()
    }

    companion object {
        const val ID = Notifications.WORK

        private val open = LinkedHashSet<WorkNotification>()
        private var lastShown = 0L

        private var shown: PipelineStatus? = null
        private var posted = false

        internal fun silent(status: PipelineStatus): Boolean =
            when (status.running) {
                StageId.Analysis, StageId.Tidy -> true
                StageId.Derive -> (status.runningLeft ?: 0) == 0
                else -> false
            }

        @Volatile private var intents: Pair<PendingIntent?, PendingIntent>? = null

        // One for every lane, kept a moment between runs so back-to-back runs don't flicker.
        suspend fun whileOpen(context: Context, status: Flow<PipelineStatus>) {
            var shown: WorkNotification? = null
            try {
                status.collectLatest { status ->
                    if (status.running != null) {
                        (shown ?: WorkNotification(context).also { shown = it }).show(status)
                    } else {
                        delay(DISMISS_AFTER)
                        shown?.dismiss()
                        shown = null
                    }
                }
            } finally {
                shown?.dismiss()
            }
        }

        private val DISMISS_AFTER = 1.seconds

        // Left by a process that died mid-run; nothing else would remove it until a later run ends.
        fun clearLeftOver(context: Context) {
            synchronized(open) {
                if (open.isEmpty()) {
                    posted = false
                    context.getSystemService(NotificationManager::class.java).cancel(ID)
                }
            }
        }

        // A fresh builder each time: build() hands out the builder's own notification, so a shared
        // builder let a run change it while the system parcelled it ("Duplicate key in ArrayMap").
        private fun builder(context: Context): Notification.Builder {
            val (open, pause) =
                intents ?: synchronized(this) { intents ?: setUp(context.applicationContext).also { intents = it } }
            return Notification
                .Builder(context.applicationContext, Notifications.WORK_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, context.getString(R.string.lv_work_pause), pause).build())
        }

        private fun setUp(context: Context): Pair<PendingIntent?, PendingIntent> {
            // A user-initiated job shows this as its notification before anything is posted.
            Notifications.createChannels(context)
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
        runAsync(context) {
            context.startedEngine().settings.pause()
        }
    }
}
