// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Background work grouped by what it consumes, each lane run by its own [Pipeline], so one never
 * waits on another. Lanes that [takesTurns] would fight for memory, heat or the kept store (decoding
 * originals, model sessions, compaction), so they share one [Turns]; the rest run beside anything.
 * Turn priority is declaration order.
 */
enum class Lane(val takesTurns: Boolean) {
    /** Keys, other devices' choices, the library's copy: a few KB. */
    Sync(false),

    /** Places, search words and thumbnails from what the phone keeps; Drive listing; details. */
    Indexing(false),

    /** Previews, then their analysis, newest first. */
    Media(true),

    /** This device's content to the hidden app folder. */
    Backup(true),

    /** Long-gone files, archive, compaction, unused restored data. */
    Tidy(true),
}

/** Who may run a lane now: one run at a time per lane, and per [Turns] among those that share one. */
interface LaneHold {
    /** Held by more than one lane, so its holder is always one lane's. */
    val shared: Boolean

    fun tryTake(lane: Lane): Boolean

    /** Cancellable: a waiter cancelled before its turn leaves no trace. */
    suspend fun take(lane: Lane)

    fun release(lane: Lane)

    /** Another lane waits that should go first: the holder stops within one file. */
    fun outranked(lane: Lane): Boolean
}

/** A lane's own: its app run and a job's run take turns, nothing else. */
class OwnLock : LaneHold {
    private val mutex = Mutex()

    override val shared = false

    override fun tryTake(lane: Lane) = mutex.tryLock()

    override suspend fun take(lane: Lane) = mutex.lock()

    override fun release(lane: Lane) = mutex.unlock()

    override fun outranked(lane: Lane) = false
}

/**
 * One holder at a time among the lanes that take turns. On release the turn goes to the waiting lane
 * of highest priority, or to one that hasn't had a turn for [starve], which then keeps it until it
 * lets go, so Tidy is never held off for good by a library-sized backlog. Turns are counted within
 * one process.
 */
class Turns(private val clock: Clock, private val starve: Duration = Duration.ofDays(1)) : LaneHold {
    override val shared = true

    private class Waiter(val lane: Lane, val granted: CompletableDeferred<Unit> = CompletableDeferred())

    private var holder: Lane? = null

    // Given the turn for having waited [starve]: no one outranks it until it lets go.
    private var starvedHolder = false

    private val waiting = mutableListOf<Waiter>()

    private val lastTurn = mutableMapOf<Lane, Instant>()

    @Synchronized
    override fun tryTake(lane: Lane): Boolean {
        if (holder != null) return false
        grant(lane)
        return true
    }

    override suspend fun take(lane: Lane) {
        val waiter =
            synchronized(this) {
                if (holder == null) {
                    grant(lane)
                    return
                }
                lastTurn.putIfAbsent(lane, clock.instant())
                Waiter(lane).also { waiting += it }
            }
        try {
            waiter.granted.await()
        } catch (e: CancellationException) {
            // Granted as it was cancelled: the turn is passed on, never kept by no one.
            synchronized(this) {
                if (!waiting.remove(waiter)) release(lane)
            }
            throw e
        }
    }

    @Synchronized
    override fun release(lane: Lane) {
        check(holder == lane) { "$lane released a turn $holder holds" }
        holder = null
        starvedHolder = false
        val next = waiting.minWithOrNull(compareBy<Waiter> { !starved(it.lane) }.thenBy { it.lane }) ?: return
        waiting.remove(next)
        starvedHolder = starved(next.lane)
        grant(next.lane)
        next.granted.complete(Unit)
    }

    @Synchronized
    override fun outranked(lane: Lane): Boolean =
        !(holder == lane && starvedHolder) && waiting.any { it.lane < lane || (it.lane != lane && starved(it.lane)) }

    private fun grant(lane: Lane) {
        holder = lane
        lastTurn[lane] = clock.instant()
    }

    // A lane never given a turn counts from its first wait (take), not as starved at once.
    private fun starved(lane: Lane): Boolean = lastTurn[lane]?.let { clock.instant().isAfter(it.plus(starve)) } == true
}
