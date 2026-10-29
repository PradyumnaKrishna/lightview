// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.budget

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.io.LocalStorage
import `in`.onpy.lightview.engine.io.writing
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/**
 * Daily limit on bytes read from originals, so the initial backfill is spread over
 * days instead of downloading the library in one burst. Days follow the device's
 * local calendar.
 *
 * The budget is a reservation ledger, so background reads never overshoot the limit,
 * however many run at once or however long they read:
 * - before a background read, [reserve] holds its expected bytes, or refuses when
 *   they do not fit beside today's usage and the other reservations;
 * - the read goes through [Reservation.meter], which grows the reservation when the
 *   read needs more, and refuses the read when today has no room left;
 * - [Reservation.settle] then counts the bytes actually read as used and frees the
 *   rest, whether the read finished, failed or was cancelled;
 * - [closeInterrupted], when the engine opens, counts reservations a dead process
 *   left as used in full: bandwidth wasted by a kill is counted, not hidden.
 *
 * The user's own reads (opening a photo, View original, Save, Share) are counted
 * through [record] ([MeteredMediaSource]) but never limited.
 */
class DownloadBudget(
    private val db: CatalogDatabase,
    val dailyLimitBytes: Long,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val zone: ZoneId = clock.zone,
) {
    /** Bytes counted today: settled background reads, reservations of dead runs, and the user's reads. */
    fun usedToday(): Long = usedOn(today())

    /** Bytes held today by reads in progress. */
    fun reservedToday(): Long = db.downloadUsageQueries.reservedOn(today()).executeAsOne()

    /** Bytes a new reservation may still take today. */
    fun roomToday(): Long = roomOn(today())

    /**
     * Holds [bytes] of today's budget for one background read.
     *
     * @return the reservation, which the caller must [settle][Reservation.settle]; or
     *   null when [bytes] do not fit, and the read must wait (for reads in flight to
     *   settle, or for tomorrow).
     */
    fun reserve(bytes: Long): Reservation? {
        require(bytes >= 0) { "Negative reservation: $bytes" }
        val day = today()
        return synchronized(ledger) {
            db.transactionWithResult {
                if (bytes > roomOn(day)) return@transactionWithResult null
                db.downloadUsageQueries.reserve(day, bytes)
                Reservation(this@DownloadBudget, db.downloadUsageQueries.lastReservation().executeAsOne(), day, bytes)
            }
        }
    }

    /** Counts a user's read of [bytes]; never refused. */
    fun record(bytes: Long) {
        if (bytes > 0) db.downloadUsageQueries.add(today(), bytes)
    }

    /**
     * Counts every reservation left open as used in full, on the day it was made; call
     * only when the engine opens, when no read of this process holds one.
     */
    fun closeInterrupted() {
        synchronized(ledger) {
            db.writing {
                for (left in db.downloadUsageQueries.allReservations().executeAsList()) {
                    if (left.bytes > 0) db.downloadUsageQueries.add(left.day, left.bytes)
                }
                db.downloadUsageQueries.dropAllReservations()
            }
        }
    }

    /** Adds [bytes] to reservation [id] of [day] when they fit; see [Reservation.meter]. */
    internal fun grow(id: Long, day: String, bytes: Long): Boolean =
        synchronized(ledger) {
            db.transactionWithResult {
                if (bytes > roomOn(day)) return@transactionWithResult false
                db.downloadUsageQueries.growReservation(bytes, id)
                true
            }
        }

    /** Replaces reservation [id] of [day] with the [bytes] actually read. */
    internal fun settle(id: Long, day: String, bytes: Long) {
        synchronized(ledger) {
            db.writing {
                if (bytes > 0) db.downloadUsageQueries.add(day, bytes)
                db.downloadUsageQueries.dropReservation(id)
            }
        }
    }

    private fun usedOn(day: String): Long = db.downloadUsageQueries.bytesOn(day).executeAsOneOrNull() ?: 0L

    private fun roomOn(day: String): Long =
        (dailyLimitBytes - usedOn(day) - db.downloadUsageQueries.reservedOn(day).executeAsOne()).coerceAtLeast(0)

    private fun today(): String = LocalDate.now(clock.withZone(zone)).toString()

    private companion object {
        /**
         * Serialises every check-and-reserve in the process, whichever instance makes it:
         * engines create a budget per pass, and passes run side by side.
         */
        val ledger = Any()
    }
}

/** Thread-safe: the read runs on an IO thread while the pass that made it settles it. */
class Reservation internal constructor(
    private val budget: DownloadBudget,
    private val id: Long,
    private val day: String,
    private var reserved: Long,
) {
    private var claimed = 0L
    private var settled = false

    /** A refused read throws a [SourceException] that says nothing about the file: check this first. */
    @get:Synchronized
    var refused = false
        private set

    /**
     * [file], reading within this reservation. A read past it grows the reservation
     * (by [GROW_BYTES] when that fits, else by what the read needs); when today has no
     * room for it, the read throws a [SourceException] and sets [refused]. After
     * [settle], every read is refused, so a cancelled download stops at its next read.
     */
    fun meter(file: SourceFile): SourceFile =
        object : SourceFile by file {
            override fun read(position: Long, dst: ByteBuffer): Int {
                val wanted = minOf(dst.remaining().toLong(), file.size - position)
                if (wanted <= 0) return file.read(position, dst)
                if (!claim(wanted)) throw SourceException(SourceError.Unknown, "Today's download limit is reached")
                var n = 0
                try {
                    n = file.read(position, dst)
                } finally {
                    unclaim(wanted - n.coerceAtLeast(0))
                }
                return n
            }
        }

    /**
     * Counts the bytes read through [meter] as used and frees the rest of the
     * reservation. Call once the read ends, however it ends; later calls do nothing.
     */
    @Synchronized
    fun settle() {
        if (settled) return
        settled = true
        try {
            budget.settle(id, day, claimed)
        } catch (e: Exception) {
            // The catalog is full: the reservation stays, and counts in full when the
            // engine next opens, so the bytes are never lost from the count.
            LocalStorage.fullIn(e) ?: throw e
        }
    }

    @Synchronized
    private fun claim(bytes: Long): Boolean {
        if (settled) return false
        val missing = claimed + bytes - reserved
        if (missing > 0) {
            val grown =
                when {
                    budget.grow(id, day, maxOf(missing, GROW_BYTES)) -> maxOf(missing, GROW_BYTES)
                    budget.grow(id, day, missing) -> missing
                    else -> return false.also { refused = true }
                }
            reserved += grown
        }
        claimed += bytes
        return true
    }

    @Synchronized
    private fun unclaim(bytes: Long) {
        // After settling, the count is final: a read under way when it settled was counted in full.
        if (!settled) claimed -= bytes
    }

    private companion object {
        /** Growth step, so a long read grows its reservation every few blocks rather than every one. */
        const val GROW_BYTES = 1L shl 20
    }
}

/**
 * Wraps a source so every byte an original costs is recorded against [budget], for
 * the user's reads, which are counted but never limited: the bytes its reads
 * received from the network ([SourceFile.bytesReceived]) where the source counts
 * them, otherwise the bytes read. (Background reads go through a [Reservation],
 * which counts bytes read: they are range reads, which receive what they read.)
 *
 * Counts are flushed every [flushEveryBytes] and on close, so a crash loses at most
 * that much accounting.
 */
class MeteredMediaSource(
    private val delegate: MediaSource,
    private val budget: DownloadBudget,
    private val flushEveryBytes: Long = 8L * 1024 * 1024,
) : MediaSource {
    override val root: SourceDir get() = delegate.root

    override fun list(dir: SourceDir): Listing = delegate.list(dir)

    override fun probe(locator: String): Presence = delegate.probe(locator)

    override fun open(locator: String, pattern: ReadPattern): SourceFile {
        val file = delegate.open(locator, pattern)
        return object : SourceFile by file {
            private var read = 0L
            private var recorded = 0L

            private val cost: Long get() = file.bytesReceived ?: read

            override fun read(position: Long, dst: ByteBuffer): Int {
                val n = file.read(position, dst)
                if (n > 0) {
                    read += n
                    if (cost - recorded >= flushEveryBytes) flush()
                }
                return n
            }

            override fun close() {
                flush()
                file.close()
            }

            private fun flush() {
                val total = cost
                budget.record(total - recorded)
                recorded = total
            }
        }
    }
}
