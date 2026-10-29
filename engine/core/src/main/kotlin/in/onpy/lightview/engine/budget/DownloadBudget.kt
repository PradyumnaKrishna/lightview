// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.budget

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/**
 * Daily limit on bytes read from originals, so the initial backfill is spread over
 * days instead of downloading the library in one burst.
 *
 * The budget only reports; background workers decide to stop when
 * [hasRoomForAnotherItem] is false. User-initiated reads such as opening a photo
 * are counted but never blocked. Days follow the device's local calendar.
 */
class DownloadBudget(
    private val db: CatalogDatabase,
    val dailyLimitBytes: Long,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val zone: ZoneId = clock.zone,
) {
    fun usedToday(): Long = db.downloadUsageQueries.bytesOn(today()).executeAsOneOrNull() ?: 0L

    /**
     * True while today's usage is below the limit. A worker checks this before each
     * item and always finishes the items it started, so a day may overshoot by at most
     * the files it reads at once.
     */
    fun hasRoomForAnotherItem(): Boolean = usedToday() < dailyLimitBytes

    fun record(bytes: Long) {
        if (bytes > 0) db.downloadUsageQueries.add(today(), bytes)
    }

    private fun today(): String = LocalDate.now(clock.withZone(zone)).toString()
}

/**
 * Wraps a source so every byte read from an original is recorded against [budget].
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

    override fun open(locator: String): SourceFile {
        val file = delegate.open(locator)
        return object : SourceFile by file {
            private var unrecorded = 0L

            override fun read(position: Long, dst: ByteBuffer): Int {
                val n = file.read(position, dst)
                if (n > 0) {
                    unrecorded += n
                    if (unrecorded >= flushEveryBytes) flush()
                }
                return n
            }

            override fun close() {
                flush()
                file.close()
            }

            private fun flush() {
                budget.record(unrecorded)
                unrecorded = 0
            }
        }
    }
}
