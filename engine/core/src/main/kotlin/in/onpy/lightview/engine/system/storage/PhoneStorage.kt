// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.storage

import `in`.onpy.lightview.engine.browse.OriginalCache
import `in`.onpy.lightview.engine.data.db.LocalFiles
import `in`.onpy.lightview.engine.library.previews.PreviewEstimate
import `in`.onpy.lightview.engine.library.previews.PreviewEstimates
import `in`.onpy.lightview.engine.system.settings.Settings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File

class PhoneStorage internal constructor(
    private val root: File,
    private val originals: OriginalCache,
    private val io: CoroutineDispatcher,
    private val previewEstimates: PreviewEstimates,
    private val settings: Settings,
) {
    suspend fun use(): StorageUse =
        withContext(io) {
            val previews = sizeOf(LocalFiles(root).masters)
            val thumbnails = sizeOf(LocalFiles(root).thumbnails)

            fun database(name: String) =
                root
                    .listFiles { file ->
                        file.name == name || file.name.startsWith("$name-")
                    }.orEmpty()
                    .sumOf { it.length() }
            val kept = database("kept.db")
            val catalog = database("catalog.db")
            val models = sizeOf(LocalFiles(root).models)
            val analysis = database("derived.db")
            StorageUse(
                previewBytes = previews,
                thumbnailBytes = thumbnails,
                keptBytes = kept,
                catalogBytes = catalog,
                modelBytes = models,
                analysisBytes = analysis,
                otherBytes = sizeOf(root) - previews - thumbnails - kept - catalog - models - analysis,
                originalCacheBytes = originals.cachedBytes(),
            )
        }

    private fun sizeOf(dir: File): Long = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** @return the bytes freed. */
    suspend fun clearOriginalCache(): Long =
        withContext(io) {
            originals.cachedBytes().also { originals.clear() }
        }

    suspend fun previewEstimates(): List<PreviewEstimate> = previewEstimates.all(settings.value.dailyLimit.bytes)
}

data class StorageUse(
    val previewBytes: Long,
    val thumbnailBytes: Long,
    val keptBytes: Long,
    val catalogBytes: Long,
    val modelBytes: Long,
    val analysisBytes: Long,
    val otherBytes: Long,
    val originalCacheBytes: Long,
)
