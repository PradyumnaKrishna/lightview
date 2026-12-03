// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.io.LocalFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Space Light View takes on the phone, measured from its files. */
internal class PhoneStorage(private val root: File, private val originals: Originals) {
    suspend fun use(): StorageUse =
        withContext(Dispatchers.IO) {
            val previews = sizeOf(LocalFiles(root).masters)
            val thumbnails = sizeOf(LocalFiles(root).thumbnails)

            fun database(name: String) =
                root
                    .listFiles { file ->
                        file.name == name || file.name.startsWith("$name-")
                    }.orEmpty()
                    .sumOf { it.length() }
            val details = database("kept.db")
            val catalog = database("catalog.db")
            val models = sizeOf(File(root, MODELS))
            val analysis = database("derived.db")
            StorageUse(
                previewBytes = previews,
                thumbnailBytes = thumbnails,
                detailBytes = details,
                catalogBytes = catalog,
                modelBytes = models,
                analysisBytes = analysis,
                otherBytes = sizeOf(root) - previews - thumbnails - details - catalog - models - analysis,
                originalCacheBytes = originals.cachedBytes(),
            )
        }

    private fun sizeOf(dir: File): Long = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** @return the bytes freed. */
    suspend fun clearOriginalCache(): Long =
        withContext(Dispatchers.IO) {
            originals.cachedBytes().also { originals.clear() }
        }
}

data class StorageUse(
    val previewBytes: Long,
    val thumbnailBytes: Long,
    val detailBytes: Long,
    val catalogBytes: Long,
    val modelBytes: Long,
    val analysisBytes: Long,
    val otherBytes: Long,
    val originalCacheBytes: Long,
)

/** In no-backup storage. */
internal const val MODELS = "models"
