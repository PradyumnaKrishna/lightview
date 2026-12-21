// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.previews

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.data.kept.KeptStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneOffset

enum class PreviewScope {
    All,

    LastYear,

    Opened,
    ;

    /** Wall clock read as UTC, as `local_date_time` stores it. */
    fun since(now: LocalDateTime): Long =
        when (this) {
            All -> Long.MIN_VALUE
            LastYear -> now.minusMonths(12).toInstant(ZoneOffset.UTC).toEpochMilli()
            Opened -> Long.MAX_VALUE
        }

    internal fun since(today: Today): Long = since(today.dateTime())
}

/** [days] is null when no daily limit is set. */
data class PreviewEstimate(
    val scope: PreviewScope,
    val items: Long,
    val downloadBytes: Long,
    val storageBytes: Long,
    val days: Long?,
)

/** What each preview scope would download and keep. Photos are read whole, videos only for one frame. */
internal class PreviewEstimates(
    private val database: CatalogDatabase,
    private val kept: KeptStore,
    private val today: Today,
    private val io: CoroutineDispatcher,
) {
    suspend fun all(dailyLimit: Long?): List<PreviewEstimate> =
        withContext(io) {
            val masterBytes = kept.masterAverage() ?: TYPICAL_MASTER_BYTES
            PreviewScope.entries.map { estimate(it, masterBytes, dailyLimit) }
        }

    suspend fun downloadBytes(scope: PreviewScope): Long =
        withContext(io) { estimate(scope, masterBytes = 0.0, dailyLimit = null).downloadBytes }

    private fun estimate(scope: PreviewScope, masterBytes: Double, dailyLimit: Long?): PreviewEstimate {
        val due = database.previewQueries.masterEstimate(scope.since(today.dateTime())).executeAsOne()
        val downloadBytes = due.photo_bytes + due.videos * TYPICAL_VIDEO_FRAME_BYTES
        return PreviewEstimate(
            scope = scope,
            items = due.items,
            downloadBytes = downloadBytes,
            storageBytes = (due.items * masterBytes).toLong(),
            days = dailyLimit?.let { (downloadBytes + it - 1) / it },
        )
    }

    private companion object {
        /** Measured about 90 KB per master on the fixtures. */
        const val TYPICAL_MASTER_BYTES = 100_000.0

        /** A 543 MB fixture video read under 1 MB for its frame. */
        const val TYPICAL_VIDEO_FRAME_BYTES = 2_000_000L
    }
}
