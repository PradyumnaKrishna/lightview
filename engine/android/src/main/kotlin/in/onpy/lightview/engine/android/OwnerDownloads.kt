// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.format.Formatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Downloads the user started: an original to view, a share, a save. Each is followed
 * in a system notification of its own, with its progress and a **Stop** action, so it
 * stays visible after the viewer closes or the app goes to the background; when it ends,
 * the notification says how it went. The share or save under way is also what the app's
 * toast shows ([exporting]).
 *
 * Notifications are posted only when allowed, and updated at most once a second (Android
 * drops faster updates). A hidden item's name is never shown: the shade is visible on the
 * lock screen.
 */
class OwnerDownloads internal constructor(private val context: Context) {
    enum class Kind { View, Share, Save }

    data class Progress(val kind: Kind, val file: Int, val files: Int, val bytes: Long, val totalBytes: Long)

    data class Ending(val title: String, val failed: Boolean)

    inner class Tracker internal constructor(
        internal val id: Int,
        val kind: Kind,
        val files: Int,
        val totalBytes: Long,
        private val name: String?,
    ) {
        private val finished = AtomicLong()
        private val current = AtomicLong()
        private val done = AtomicInteger()

        @Volatile internal var stopped = false

        @Volatile private var shownAt = 0L

        fun bytes(n: Int) {
            current.addAndGet(n.toLong())
            post(force = false)
        }

        // Counts as done either way: a cached file downloads nothing, yet progress must reach the total.
        fun fileDone(size: Long) {
            finished.addAndGet(size)
            current.set(0)
            done.incrementAndGet()
            post(force = false)
        }

        val progress: Progress
            get() =
                Progress(
                    kind,
                    file = min(files, done.get() + 1),
                    files = files,
                    bytes = min(totalBytes, finished.get() + current.get()),
                    totalBytes = totalBytes,
                )

        internal fun post(force: Boolean) {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - shownAt < UPDATE_MS) return
            shownAt = now
            notify(id, running(this))
            if (kind != Kind.View) exportState.value = exporting()
        }

        internal fun title(): String =
            when (kind) {
                Kind.View -> "Downloading the original"
                Kind.Share -> if (files == 1) "Sharing the original" else "Sharing $files files"
                Kind.Save -> if (files == 1) "Saving the original" else "Saving $files files"
            }

        internal fun line(): String {
            val p = progress
            val size =
                "${Formatter.formatShortFileSize(
                    context,
                    p.bytes,
                )} of ${Formatter.formatShortFileSize(context, p.totalBytes)}"
            val which = if (files > 1) "${p.file} of $files · " else name?.let { "$it · " } ?: ""
            return which + size
        }
    }

    private val running = ConcurrentHashMap<Int, Pair<Tracker, Job>>()
    private val exportState = MutableStateFlow<Progress?>(null)

    val exports: StateFlow<Progress?> = exportState.asStateFlow()
    private val ids = AtomicInteger(FIRST_ID)

    /**
     * Runs [block] as a download the user follows in a notification and can stop. [name]
     * is shown for a single file; pass null for a hidden item.
     *
     * @param stopped what to return when the user stops it (from the notification or
     *   [stopExport]); the caller's own cancellation still throws.
     * @param ending the notification [block]'s result leaves; null removes it.
     */
    suspend fun <T> run(
        kind: Kind,
        files: Int,
        totalBytes: Long,
        name: String?,
        stopped: () -> T,
        ending: (T) -> Ending?,
        block: suspend (Tracker) -> T,
    ): T =
        coroutineScope {
            val tracker = Tracker(ids.getAndIncrement(), kind, files, totalBytes, name)
            val work = async { block(tracker) }
            running[tracker.id] = tracker to work
            tracker.post(force = true)
            try {
                val result = work.await()
                finish(tracker.id, ending(result))
                result
            } catch (e: CancellationException) {
                // Stopped by the user: an answer, not a failure. Anything else cancels the caller.
                if (!tracker.stopped) {
                    cancel(tracker.id)
                    throw e
                }
                finish(tracker.id, Ending("Stopped", failed = false))
                stopped()
            } finally {
                running.remove(tracker.id)
                exportState.value = exporting()
            }
        }

    fun stop(id: Int) {
        running[id]?.let { (tracker, job) ->
            tracker.stopped = true
            job.cancel()
        }
    }

    private fun exporting(): Progress? =
        running.values
            .map { it.first }
            .filter { it.kind != Kind.View }
            .maxByOrNull { it.id }
            ?.progress

    fun stopExport() {
        running.values.filter { it.first.kind != Kind.View }.forEach { stop(it.first.id) }
    }

    private fun finish(id: Int, ending: Ending?) {
        if (ending == null) return cancel(id)
        notify(
            id,
            builder()
                .setContentTitle(ending.title)
                .setSmallIcon(if (ending.failed) ICON_FAILED else ICON_DONE)
                .setAutoCancel(true)
                .apply { if (!ending.failed) setTimeoutAfter(DONE_SHOWN_MS) }
                .build(),
        )
    }

    private fun running(tracker: Tracker): Notification {
        val p = tracker.progress
        val stop =
            PendingIntent.getBroadcast(
                context,
                tracker.id,
                Intent(context, StopDownloadReceiver::class.java).putExtra(EXTRA_ID, tracker.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val permille = if (p.totalBytes > 0) (p.bytes * 1000 / p.totalBytes).toInt() else 0
        return builder()
            .setContentTitle(tracker.title())
            .setContentText(tracker.line())
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setProgress(1000, permille, p.totalBytes <= 0)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun builder(): Notification.Builder {
        manager().createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads you start", NotificationManager.IMPORTANCE_LOW),
        )
        return Notification.Builder(context, CHANNEL).setOnlyAlertOnce(true)
    }

    private fun notify(id: Int, notification: Notification) {
        val manager = manager()
        if (manager.areNotificationsEnabled()) manager.notify(id, notification)
    }

    private fun cancel(id: Int) = manager().cancel(id)

    private fun manager() = context.getSystemService(NotificationManager::class.java)

    internal companion object {
        const val EXTRA_ID = "in.onpy.lightview.download"
        private const val CHANNEL = "lightview.downloads"

        /** Above the background work notification's ID (1). */
        private const val FIRST_ID = 100
        private const val UPDATE_MS = 1_000L
        private const val DONE_SHOWN_MS = 5_000L
        private val ICON_FAILED = android.R.drawable.stat_notify_error
        private val ICON_DONE = android.R.drawable.stat_sys_download_done
    }
}

/** A download notification's Stop action. */
class StopDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(OwnerDownloads.EXTRA_ID, -1)
        if (id >= 0) {
            context.applicationContext.engine.downloads
                .stop(id)
        }
    }
}
