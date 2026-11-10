// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.io.LocalFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Space Light View takes on the phone, measured from its files in no-backup storage
 * ([root]) and the original cache ([originals]), for Settings › Storage and the
 * diagnostics report.
 */
internal class PhoneStorage(private val root: File, private val originals: Originals) {
    /**
     * Space the app takes on the phone, by what it holds: kept master previews,
     * thumbnails, the photo details downloaded from the cloud (header blocks and tag
     * dumps, in the kept store), the catalog built from them, everything else (the
     * user's choices, settings), and the original cache. Measured from the files.
     */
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
            StorageUse(
                previewBytes = previews,
                thumbnailBytes = thumbnails,
                detailBytes = details,
                catalogBytes = catalog,
                otherBytes = sizeOf(root) - previews - thumbnails - details - catalog,
                originalCacheBytes = originals.cachedBytes(),
            )
        }

    private fun sizeOf(dir: File): Long = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** Empties the original cache, which costs only downloads again; the bytes it freed. */
    suspend fun clearOriginalCache(): Long =
        withContext(Dispatchers.IO) {
            originals.cachedBytes().also { originals.clear() }
        }
}

/** What [PhoneStorage.use] measured, in bytes. */
data class StorageUse(
    val previewBytes: Long,
    val thumbnailBytes: Long,
    val detailBytes: Long,
    val catalogBytes: Long,
    /** Everything else: the user's albums and choices, settings. */
    val otherBytes: Long,
    val originalCacheBytes: Long,
)
