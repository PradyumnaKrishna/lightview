// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.media

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.format.Formatter
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.notices.Notifications
import `in`.onpy.lightview.engine.android.notices.plural
import `in`.onpy.lightview.engine.android.runAsync
import `in`.onpy.lightview.engine.browse.DownloadTracker
import `in`.onpy.lightview.engine.browse.ExportRun
import `in`.onpy.lightview.engine.browse.ItemExport
import `in`.onpy.lightview.engine.browse.OriginalResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.NumberFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Notifications are updated at most once a second (Android drops faster updates). No file's name
 * is shown: the shade is visible on the lock screen, and a hidden item's must never be.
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
        private val videos: Boolean,
    ) : DownloadTracker {
        private val finished = AtomicLong()
        private val current = AtomicLong()
        private val done = AtomicInteger()

        @Volatile internal var stopped = false

        @Volatile private var shownAt = 0L

        override fun bytes(n: Int) {
            current.addAndGet(n.toLong())
            post(force = false)
        }

        override fun fileDone(size: Long) {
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
            Notifications.post(context, id, running(this))
            if (kind != Kind.View) exportState.value = exporting()
        }

        internal fun title(): String {
            if (kind == Kind.View) return context.getString(R.string.lv_originals_opening)
            val (one, many) =
                when {
                    kind == Kind.Share && videos -> {
                        R.string.lv_originals_sharing_video_one to R.plurals.lv_originals_sharing_videos
                    }

                    kind == Kind.Share -> {
                        R.string.lv_originals_sharing_one to R.plurals.lv_originals_sharing
                    }

                    videos -> {
                        R.string.lv_originals_saving_video_one to R.plurals.lv_originals_saving_videos
                    }

                    else -> {
                        R.string.lv_originals_saving_one to R.plurals.lv_originals_saving
                    }
                }
            return context.plural(one, many, files)
        }

        internal fun line(): String {
            val p = progress
            return context.getString(
                R.string.lv_originals_progress,
                Formatter.formatShortFileSize(context, p.bytes),
                Formatter.formatShortFileSize(context, p.totalBytes),
            )
        }
    }

    private val running = ConcurrentHashMap<Int, Pair<Tracker, Job>>()
    private val exportState = MutableStateFlow<Progress?>(null)

    val exports: StateFlow<Progress?> = exportState.asStateFlow()
    private val ids = AtomicInteger(FIRST_ID)

    /**
     * @param stopped returned when the user stops it; the caller's own cancellation still throws.
     * @param videos every file is a video, which the notice names.
     */
    suspend fun <T> run(
        kind: Kind,
        files: Int,
        totalBytes: Long,
        stopped: () -> T,
        ending: (T) -> Ending?,
        videos: Boolean = false,
        block: suspend (Tracker) -> T,
    ): T =
        coroutineScope {
            val tracker = Tracker(ids.getAndIncrement(), kind, files, totalBytes, videos)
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
                finish(tracker.id, Ending(context.getString(R.string.lv_originals_stopped), failed = false))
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
        Notifications.post(
            context,
            id,
            builder()
                .setContentTitle(ending.title)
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
            .setOngoing(true)
            .setProgress(1000, permille, p.totalBytes <= 0)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.lv_originals_stop), stop).build())
            .build()
    }

    private fun builder(): Notification.Builder =
        Notification
            .Builder(context, Notifications.TRANSFERS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setOnlyAlertOnce(true)

    private fun cancel(id: Int) = manager().cancel(id)

    private fun manager() = context.getSystemService(NotificationManager::class.java)

    internal companion object {
        const val EXTRA_ID = "in.onpy.lightview.download"

        private const val FIRST_ID = Notifications.FIRST_DOWNLOAD
        private const val UPDATE_MS = 1_000L
        private const val DONE_SHOWN_MS = 5_000L
    }
}

// Off the main thread: a notification outlives the process, and building the engine again opens the databases.
class StopDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(OwnerDownloads.EXTRA_ID, -1)
        if (id < 0) return
        runAsync(context) { context.engine.downloads.stop(id) }
    }
}

internal fun OriginalResult.ending(context: Context): OwnerDownloads.Ending =
    when (this) {
        is OriginalResult.Ready -> OwnerDownloads.Ending(context.getString(R.string.lv_originals_ready), failed = false)
        else -> OwnerDownloads.Ending(context.getString(R.string.lv_originals_open_failed), failed = true)
    }

/** [videos]: every file is a video, which the ending names. */
internal fun ExportRun.ending(context: Context, files: Int, saved: Boolean, videos: Boolean): OwnerDownloads.Ending? {
    val done = results.count { it is ItemExport.Done }
    return when {
        files == 0 -> {
            null
        }

        done == files -> {
            if (saved) {
                val many = if (videos) R.plurals.lv_originals_saved_videos else R.plurals.lv_originals_saved
                OwnerDownloads.Ending(context.plural(R.string.lv_originals_saved_one, many, done), failed = false)
            } else {
                null
            }
        }

        done == 0 -> {
            val (one, many) =
                when {
                    saved && videos -> {
                        R.string.lv_originals_save_failed_video_one to R.plurals.lv_originals_save_failed_videos
                    }

                    saved -> {
                        R.string.lv_originals_save_failed_one to R.plurals.lv_originals_save_failed
                    }

                    videos -> {
                        R.string.lv_originals_share_failed_video_one to R.plurals.lv_originals_share_failed_videos
                    }

                    else -> {
                        R.string.lv_originals_share_failed_one to R.plurals.lv_originals_share_failed
                    }
                }
            OwnerDownloads.Ending(context.plural(one, many, files), failed = true)
        }

        else -> {
            val some =
                when {
                    saved && videos -> R.plurals.lv_originals_saved_some_videos
                    saved -> R.plurals.lv_originals_saved_some
                    videos -> R.plurals.lv_originals_shared_some_videos
                    else -> R.plurals.lv_originals_shared_some
                }
            OwnerDownloads.Ending(
                context.plural(some, files, NumberFormat.getIntegerInstance().format(done)),
                failed = true,
            )
        }
    }
}
