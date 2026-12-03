// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.source.Cause
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Safe to use from any thread.
 *
 * @param keepRecent kept per stage, so a long run of one stage (hours of analysis) never pushes the others out.
 */
class Activity(private val clock: Clock = Clock.systemUTC(), private val keepRecent: Int = 30) {
    enum class Stage { Listing, Details, Preview, Opening, Analysis }

    enum class Outcome { Done, Failed, Stopped }

    sealed interface Why {
        data class Source(val cause: Cause) : Why

        data object DailyLimit : Why

        data object DetailsUnreadable : Why

        data object Undecodable : Why
    }

    inner class Work internal constructor(
        val stage: Stage,
        /** Null while listing a folder. */
        val assetId: String?,
        val name: String,
        totalBytes: Long?,
    ) {
        val startedAt: Instant = clock.instant()
        private val read = AtomicLong()

        @Volatile var totalBytes: Long? = totalBytes
            private set

        fun expect(bytes: Long) {
            totalBytes = bytes
            changed()
        }

        val bytesRead: Long get() = read.get()

        fun read(bytes: Int) {
            if (bytes > 0) {
                read.addAndGet(bytes.toLong())
                changed()
            }
        }

        fun finish(outcome: Outcome, why: Why? = null) {
            if (inFlight.remove(this) == null) return
            synchronized(recent) {
                recent.addFirst(Finished(this, outcome, why, clock.instant()))
                if (recent.count { it.work.stage == stage } > keepRecent) {
                    recent.removeAt(recent.indexOfLast { it.work.stage == stage })
                }
            }
            changed()
        }
    }

    class Finished(val work: Work, val outcome: Outcome, val why: Why?, val finishedAt: Instant)

    /** Both newest first. */
    class Snapshot(val inFlight: List<Work>, val recent: List<Finished>)

    private val inFlight = ConcurrentHashMap<Work, Unit>()
    private val recent = ArrayDeque<Finished>()

    // Counts changes only: watchers read the state itself through snapshot(), so a read
    // costs one compare-and-set, watched or not.
    private val version = MutableStateFlow(0L)

    private fun changed() = version.update { it + 1 }

    /** The caller must [Work.finish] it. */
    fun start(stage: Stage, assetId: String?, name: String, totalBytes: Long? = null): Work =
        Work(stage, assetId, name, totalBytes).also {
            inFlight[it] = Unit
            changed()
        }

    /** Conflates changes to at most one snapshot per [gap]; silent while nothing changes. */
    fun changes(gap: Duration = Duration.ofMillis(250)): Flow<Snapshot> =
        version.transform {
            emit(snapshot())
            delay(gap.toMillis())
        }

    fun snapshot(): Snapshot =
        Snapshot(
            inFlight.keys.sortedByDescending { it.startedAt },
            synchronized(recent) { recent.toList() },
        )
}
