// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.settings

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.kept.KeptStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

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
    private val settings: Settings,
    private val io: CoroutineDispatcher,
) {
    suspend fun all(): List<PreviewEstimate> =
        withContext(io) {
            val masterBytes = kept.masterAverage() ?: TYPICAL_MASTER_BYTES
            val current = settings.value
            PreviewScope.entries.map { scope ->
                val due =
                    database.previewQueries
                        .masterEstimate(settings.previewsSince(current.copy(previewScope = scope)))
                        .executeAsOne()
                val downloadBytes = due.photo_bytes + due.videos * TYPICAL_VIDEO_FRAME_BYTES
                PreviewEstimate(
                    scope = scope,
                    items = due.items,
                    downloadBytes = downloadBytes,
                    storageBytes = (due.items * masterBytes).toLong(),
                    days = current.dailyLimit.bytes?.let { (downloadBytes + it - 1) / it },
                )
            }
        }

    /** What a run the user asks for under [current] would download. */
    suspend fun ownerJobBytes(current: EngineSettings): Long {
        val details =
            withContext(io) {
                database.workQueries
                    .folderProgress(settings.previewsSince(current))
                    .executeAsList()
                    .sumOf { it.pending }
            }
        return details * TYPICAL_HEADER_BYTES + all().first { it.scope == current.previewScope }.downloadBytes
    }

    private companion object {
        /** Measured about 130 KB per file on the fixtures. */
        const val TYPICAL_HEADER_BYTES = 150_000L

        /** Measured about 90 KB per master on the fixtures. */
        const val TYPICAL_MASTER_BYTES = 100_000.0

        /** A 543 MB fixture video read under 1 MB for its frame. */
        const val TYPICAL_VIDEO_FRAME_BYTES = 2_000_000L
    }
}
