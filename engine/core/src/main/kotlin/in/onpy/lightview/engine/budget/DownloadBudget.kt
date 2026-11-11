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
 * Background reads never overshoot the limit, however many run at once or however long
 * they read:
 * - before a background read, [reserve] holds its expected bytes, or refuses when they
 *   do not fit beside today's usage and the other reservations;
 * - the read goes through [Reservation.meter], which grows the reservation when the
 *   read needs more, and refuses the read when today has no room left;
 * - [Reservation.settle] then counts the bytes received as used and frees the rest,
 *   whether the read finished, failed or was cancelled.
 *
 * Reservations live in memory: one budget per process, so every pass shares them.
 * Usage is saved to the catalog once [flushBytes] are unsaved, and whenever no read
 * holds a reservation, so only a process killed mid-read leaves up to that much
 * uncounted.
 *
 * The user's own reads (opening a photo, View original, Save, Share) are counted
 * through [record] ([MeteredMediaSource]) but never limited.
 *
 * @param limit today's limit, read at each reservation, so a settings change applies at once.
 */
class DownloadBudget(
    private val db: CatalogDatabase,
    private val limit: () -> Long,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val zone: () -> ZoneId = { clock.zone },
    private val flushBytes: Long = 8L shl 20,
) {
    constructor(
        db: CatalogDatabase,
        dailyLimitBytes: Long,
        clock: Clock = Clock.systemDefaultZone(),
        zone: ZoneId = clock.zone,
    ) :
        this(db, { dailyLimitBytes }, clock, { zone })

    private val reserved = mutableMapOf<String, Long>()
    private val unsaved = mutableMapOf<String, Long>()

    @Synchronized
    fun usedToday(): Long = usedOn(today())

    @Synchronized
    fun reservedToday(): Long = reserved[today()] ?: 0

    /** Bytes a new reservation may still take today. */
    @Synchronized
    fun roomToday(): Long = roomOn(today())

    /** @return null when [bytes] do not fit today; otherwise the caller must [settle][Reservation.settle] it. */
    @Synchronized
    fun reserve(bytes: Long): Reservation? {
        require(bytes >= 0) { "Negative reservation: $bytes" }
        val day = today()
        if (bytes > roomOn(day)) return null
        reserved.merge(day, bytes, Long::plus)
        return Reservation(this, day, bytes)
    }

    /**
     * Counts a background transfer of a known size, [bytes], when it fits beside today's
     * usage and the reservations: a pack of kept data to or from Drive's app data, which
     * shares the one daily limit with reads of originals. The caller transfers only on
     * true; a transfer that then fails stays counted.
     */
    @Synchronized
    fun spend(bytes: Long): Boolean {
        require(bytes >= 0) { "Negative transfer: $bytes" }
        val day = today()
        if (bytes > roomOn(day)) return false
        count(day, bytes)
        return true
    }

    @Synchronized
    fun record(bytes: Long) {
        if (bytes > 0) count(today(), bytes)
    }

    @Synchronized
    internal fun grow(day: String, bytes: Long): Boolean {
        if (bytes > roomOn(day)) return false
        reserved.merge(day, bytes, Long::plus)
        return true
    }

    @Synchronized
    internal fun settle(day: String, held: Long, used: Long) {
        reserved.merge(day, -held, Long::plus)
        count(day, used)
    }

    private fun count(day: String, bytes: Long) {
        if (bytes > 0) unsaved.merge(day, bytes, Long::plus)
        if (unsaved.values.sum() >= flushBytes || reserved.values.all { it == 0L }) save()
    }

    // On a full disk the usage stays unsaved, for the next try.
    private fun save() {
        if (unsaved.isEmpty()) return
        try {
            db.writing { unsaved.forEach { (day, bytes) -> db.downloadUsageQueries.add(day, bytes) } }
            unsaved.clear()
        } catch (e: Exception) {
            LocalStorage.fullIn(e) ?: throw e
        }
    }

    private fun usedOn(day: String): Long =
        (db.downloadUsageQueries.bytesOn(day).executeAsOneOrNull() ?: 0L) + (unsaved[day] ?: 0)

    private fun roomOn(day: String): Long = (limit() - usedOn(day) - (reserved[day] ?: 0)).coerceAtLeast(0)

    private fun today(): String = LocalDate.now(clock.withZone(zone())).toString()
}

/** Thread-safe: the read runs on an IO thread while the pass that made it settles it. */
class Reservation internal constructor(
    private val budget: DownloadBudget,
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
     * Charges what the network delivered where [file] counts it (crypt reads whole blocks and
     * tags), else the bytes read. After [settle] every read is refused, so a cancelled download
     * stops at its next read.
     */
    fun meter(file: SourceFile): SourceFile =
        object : SourceFile by file {
            override fun read(position: Long, dst: ByteBuffer): Int {
                val wanted = minOf(dst.remaining().toLong(), file.size - position)
                if (wanted <= 0) return file.read(position, dst)
                if (!claim(wanted)) throw SourceException(SourceError.Unknown, "Today's download limit is reached")
                val before = file.bytesReceived
                var n = 0
                try {
                    n = file.read(position, dst)
                } finally {
                    val cost = before?.let { file.bytesReceived!! - it } ?: n.coerceAtLeast(0).toLong()
                    unclaim(wanted - cost)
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
        budget.settle(day, reserved, claimed)
    }

    @Synchronized
    private fun claim(bytes: Long): Boolean {
        if (settled) return false
        val missing = claimed + bytes - reserved
        if (missing > 0) {
            val grown =
                when {
                    budget.grow(day, maxOf(missing, GROW_BYTES)) -> maxOf(missing, GROW_BYTES)
                    budget.grow(day, missing) -> missing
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

/** For the user's reads, counted but never limited; background reads use a [Reservation]. */
class MeteredMediaSource(private val delegate: MediaSource, private val budget: DownloadBudget) : MediaSource {
    override val root: SourceDir get() = delegate.root

    override fun list(dir: SourceDir): Listing = delegate.list(dir)

    override fun probe(locator: String): Presence = delegate.probe(locator)

    override fun open(locator: String, pattern: ReadPattern): SourceFile {
        val file = delegate.open(locator, pattern)
        return object : SourceFile by file {
            override fun read(position: Long, dst: ByteBuffer): Int {
                val before = file.bytesReceived
                return file.read(position, dst).also { n ->
                    budget.record(before?.let { file.bytesReceived!! - it } ?: n.toLong())
                }
            }
        }
    }
}
