// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * What the pipeline is doing right now, file by file, and what it just finished, for
 * the app's Activity page. Held in memory only: it describes this process's work.
 *
 * Stages call [start] when a unit of work begins (a folder listed, a file's details
 * read, a preview made, an item opened), report bytes as they read them, and
 * [Work.finish] it with its outcome. Safe to use from any thread.
 *
 * @param keepRecent finished items kept for "recently".
 * @param log receives one line per finished item, its stage, outcome, bytes and the
 *   time to each phase it [Work.mark]ed, for measuring where time goes. No file names.
 */
class Activity(
    private val clock: Clock = Clock.systemUTC(),
    private val keepRecent: Int = 30,
    private val log: (String) -> Unit = {},
) {
    enum class Stage { Listing, Details, Preview, Opening }

    enum class Outcome { Done, Failed, Stopped }

    /** One unit of work in flight. */
    inner class Work internal constructor(
        val stage: Stage,
        /** The item, when the work is about one; null while listing a folder. */
        val assetId: String?,
        /** File name, or the folder's path while listing. */
        val name: String,
        totalBytes: Long?,
    ) {
        val startedAt: Instant = clock.instant()
        private val read = AtomicLong()

        /** Bytes the work will read, when known (a whole photo); null otherwise. */
        @Volatile var totalBytes: Long? = totalBytes
            private set

        /** Sets [totalBytes] once it is known, e.g. when the file is opened. */
        fun expect(bytes: Long) {
            totalBytes = bytes
        }

        val bytesRead: Long get() = read.get()

        private val marks = mutableListOf<String>()

        /** Records that [phase] ended now, as milliseconds since the start, for the log. */
        fun mark(phase: String) {
            val elapsed = Duration.between(startedAt, clock.instant()).toMillis()
            synchronized(marks) { marks += "$phase=${elapsed}ms" }
        }

        /** Counts [bytes] read from the source for this work. */
        fun read(bytes: Int) {
            if (bytes > 0) read.addAndGet(bytes.toLong())
        }

        /** Ends this work; [detail] says why it failed or stopped. */
        fun finish(outcome: Outcome, detail: String? = null) {
            if (inFlight.remove(this) == null) return
            val elapsed = Duration.between(startedAt, clock.instant()).toMillis()
            log("$stage $outcome ${bytesRead}B ${elapsed}ms ${synchronized(marks) { marks.joinToString(" ") }}")
            synchronized(recent) {
                recent.addFirst(Finished(this, outcome, detail, clock.instant()))
                while (recent.size > keepRecent) recent.removeLast()
            }
        }
    }

    /** A finished unit of work. */
    class Finished(val work: Work, val outcome: Outcome, val detail: String?, val finishedAt: Instant)

    /** Work in flight and recently finished, newest first. */
    class Snapshot(val inFlight: List<Work>, val recent: List<Finished>)

    private val inFlight = ConcurrentHashMap<Work, Unit>()
    private val recent = ArrayDeque<Finished>()

    /** Registers work starting now; the caller must [Work.finish] it. */
    fun start(stage: Stage, assetId: String?, name: String, totalBytes: Long? = null): Work =
        Work(stage, assetId, name, totalBytes).also { inFlight[it] = Unit }

    fun snapshot(): Snapshot =
        Snapshot(
            inFlight.keys.sortedByDescending { it.startedAt },
            synchronized(recent) { recent.toList() },
        )
}

/** The file name of a locator: its last `/`-separated part. */
fun nameOf(locator: String): String = locator.substringAfterLast('/')
