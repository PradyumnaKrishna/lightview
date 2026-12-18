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

private val SHOWN: Set<StageId> = setOf(StageId.Walk, StageId.Details, StageId.Previews, StageId.Analysis)

/**
 * Safe to use from any thread.
 *
 * @param keepRecent kept per stage, so a long run of one stage (hours of analysis) never pushes the others out.
 */
class Activity(private val clock: Clock, private val keepRecent: Int = 30) {
    enum class Outcome { Done, Failed, Stopped }

    sealed interface Why {
        data class Source(val cause: Cause) : Why

        data object DailyLimit : Why

        data object DetailsUnreadable : Why

        data object Undecodable : Why
    }

    inner class Work internal constructor(
        /** Null for a [startRead]. */
        val stage: StageId?,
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

    /** The caller must [Work.finish] it; a stage the app has no words for throws here, in its own test. */
    fun start(stage: StageId, assetId: String?, name: String, totalBytes: Long? = null): Work {
        require(stage in SHOWN) { "no words for $stage" }
        return begun(stage, assetId, name, totalBytes)
    }

    /** A read the user asked for: an original opened, a video played, a preview fetched to view. */
    fun startRead(assetId: String, name: String, totalBytes: Long? = null): Work =
        begun(null, assetId, name, totalBytes)

    private fun begun(stage: StageId?, assetId: String?, name: String, totalBytes: Long?): Work =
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
