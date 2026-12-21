// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work.budget
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.data.db.LocalStorage
import `in`.onpy.lightview.engine.data.db.writing
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * Daily data limit for background work, so the initial backfill is spread over days instead
 * of downloading the library in one burst. The user's own reads are counted but never limited.
 *
 * Background reads never overshoot the limit however many run at once: each [reserve]s its
 * expected bytes first, grows the reservation as it reads ([Reservation.meter]), and
 * [settles][Reservation.settle] for what it received. Reservations live in memory, one budget
 * per process; usage is saved once [flushBytes] are unsaved or no read holds a reservation, so
 * only a process killed mid-read leaves up to that much uncounted.
 *
 * @param limit bytes, or null for none; read at each reservation, so a settings change applies at once.
 */
class DownloadBudget internal constructor(
    private val db: CatalogDatabase,
    private val limit: () -> Long?,
    private val today: Today,
    private val flushBytes: Long = 8L shl 20,
) {
    internal constructor(db: CatalogDatabase, limit: Preference<DailyLimit>, today: Today) :
        this(db, { limit.value.bytes }, today)

    constructor(
        db: CatalogDatabase,
        dailyLimitBytes: Long?,
        clock: Clock = Clock.systemDefaultZone(),
        zone: ZoneId = clock.zone,
    ) :
        this(db, { dailyLimitBytes }, Today(clock) { zone })

    private val reserved = mutableMapOf<String, Long>()
    private val unsaved = mutableMapOf<String, Long>()

    @Synchronized
    fun usedToday(): Long = usedOn(dayKey())

    @Synchronized
    fun reservedToday(): Long = reserved[dayKey()] ?: 0

    @Synchronized
    fun roomToday(): Long = roomOn(dayKey())

    /** @return null when [bytes] do not fit today; otherwise the caller must [settle][Reservation.settle] it. */
    @Synchronized
    fun reserve(bytes: Long): Reservation? {
        require(bytes >= 0) { "Negative reservation: $bytes" }
        val day = dayKey()
        if (bytes > roomOn(day)) return null
        reserved.merge(day, bytes, Long::plus)
        return Reservation(this, day, bytes)
    }

    /** @return null, without running [transfer], when [bytes] do not fit today. */
    inline fun <T> reserving(bytes: Long, transfer: (Reservation) -> T): T? {
        val reservation = reserve(bytes) ?: return null
        try {
            return transfer(reservation)
        } finally {
            reservation.settle()
        }
    }

    @Synchronized
    fun record(bytes: Long) {
        if (bytes > 0) count(dayKey(), bytes)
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

    private fun roomOn(day: String): Long {
        val limit = limit() ?: return Long.MAX_VALUE
        return (limit - usedOn(day) - (reserved[day] ?: 0)).coerceAtLeast(0)
    }

    /** When today's limit is lifted: the next local midnight. */
    fun resetsAt(): Instant = today.nextMidnight()

    private fun dayKey(): String = today.date().toString()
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
                if (!claim(wanted)) throw SourceException(SourceError.Unknown, "Today's data limit is reached")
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

    fun meter(input: InputStream): InputStream =
        object : FilterInputStream(input) {
            override fun read(): Int = super.read().also { if (it >= 0) transferred(1) }

            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { if (it > 0) transferred(it.toLong()) }

            override fun skip(n: Long): Long = super.skip(n).also { if (it > 0) transferred(it) }
        }

    /** Bytes past the reservation are counted too: they moved. */
    @Synchronized
    fun transferred(bytes: Long) {
        if (!settled) claimed += bytes
    }

    /** Call once the read ends, however it ends; later calls do nothing. */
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
