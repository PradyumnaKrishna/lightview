// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.AlbumResult
import `in`.onpy.lightview.engine.user.FileHint
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import `in`.onpy.lightview.engine.user.UserStateFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The user's choices about items, as the app makes them: marks, albums, and
 * export/import. Items arrive as asset IDs and are resolved here to the
 * [Fingerprint]s choices are kept under; an item still waiting for metadata has
 * none yet and is reported back as not ready rather than failing the request.
 *
 * Nothing here writes to the library: choices live in `user.db`, and an export is
 * written only to the phone's Downloads through MediaStore, never through a
 * document picker that could point into the cloud.
 */
class Choices internal constructor(
    private val db: CatalogDatabase,
    private val userData: UserData,
    private val resolver: ContentResolver,
    private val clock: Clock,
) {
    /** Sets or clears [mark] on the items. */
    suspend fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange =
        withContext(Dispatchers.IO) {
            val (fingerprints, notReady) = resolve(assetIds)
            userData.mark(fingerprints, mark, on)
            ItemsChange(changed = assetIds.size - notReady.size, notReady = notReady)
        }

    suspend fun createAlbum(name: String): CreateAlbumResult =
        withContext(Dispatchers.IO) {
            val valid = AlbumName.parse(name) ?: return@withContext CreateAlbumResult.InvalidName
            CreateAlbumResult.Created(userData.createAlbum(valid))
        }

    suspend fun renameAlbum(albumId: String, name: String): AlbumChange =
        withContext(Dispatchers.IO) {
            val valid = AlbumName.parse(name) ?: return@withContext AlbumChange.InvalidName
            userData.renameAlbum(albumId, valid).toChange()
        }

    suspend fun deleteAlbum(albumId: String): AlbumChange =
        withContext(Dispatchers.IO) {
            userData.deleteAlbum(albumId).toChange()
        }

    suspend fun addToAlbum(albumId: String, assetIds: List<String>): AlbumItemsChange =
        withContext(Dispatchers.IO) {
            val (fingerprints, notReady) = resolve(assetIds)
            AlbumItemsChange(userData.addToAlbum(albumId, fingerprints).toChange(), notReady)
        }

    suspend fun removeFromAlbum(albumId: String, assetIds: List<String>): AlbumItemsChange =
        withContext(Dispatchers.IO) {
            val (fingerprints, notReady) = resolve(assetIds)
            AlbumItemsChange(userData.removeFromAlbum(albumId, fingerprints).toChange(), notReady)
        }

    /** Null goes back to the newest item. */
    suspend fun setAlbumCover(albumId: String, assetId: String?): AlbumChange =
        withContext(Dispatchers.IO) {
            val cover =
                assetId?.let {
                    resolve(listOf(it)).first.singleOrNull()
                        ?: return@withContext AlbumChange.NotReady
                }
            userData.setAlbumCover(albumId, cover).toChange()
        }

    /**
     * Writes everything chosen to `Downloads/Light View/` as an export file, named by
     * the local date and time so exports never overwrite each other.
     */
    suspend fun export(): ExportResult =
        withContext(Dispatchers.IO) {
            val state = userData.snapshot()
            val hints =
                state.fingerprints
                    .map { it.hex }
                    .chunked(
                        500,
                    ).flatMap { db.assetMetadataQueries.filesFor(it).executeAsList() }
                    .associate { Fingerprint(it.fingerprint!!) to FileHint(it.name, it.parent_path, it.size) }
            val text = UserStateFile.encode(state, hints, clock.instant())
            val stamp =
                DateTimeFormatter
                    .ofPattern(
                        "yyyy-MM-dd-HHmmss",
                    ).format(clock.instant().atZone(ZoneId.systemDefault()))
            val name = "lightview-choices-$stamp.json"
            val values =
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Light View")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            val uri =
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext ExportResult.Failed("Downloads is not available")
            try {
                resolver.openOutputStream(uri, "w")!!.use { it.write(text.toByteArray()) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                ExportResult.Saved("Downloads/Light View/$name", state.marks.size, state.albums.size)
            } catch (e: IOException) {
                resolver.delete(uri, null, null)
                ExportResult.Failed(e.message ?: "Could not write the file")
            }
        }

    /**
     * Adds the choices in an export file the user picked (read once, read-only) to
     * what is already chosen. Files larger than [MAX_IMPORT_BYTES] are refused.
     */
    suspend fun import(file: Uri): ImportResult =
        withContext(Dispatchers.IO) {
            val text =
                try {
                    resolver.openInputStream(file)?.use { input ->
                        // InputStream.readNBytes needs API 33.
                        val bytes = ByteArrayOutputStream()
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            bytes.write(buffer, 0, n)
                            if (bytes.size() > MAX_IMPORT_BYTES) {
                                return@withContext ImportResult.Invalid("The file is too large to be an export")
                            }
                        }
                        bytes.toString(Charsets.UTF_8.name())
                    } ?: return@withContext ImportResult.Unreadable("The file could not be opened")
                } catch (e: IOException) {
                    return@withContext ImportResult.Unreadable(e.message ?: "The file could not be read")
                } catch (e: SecurityException) {
                    return@withContext ImportResult.Unreadable(e.message ?: "No access to the file")
                }
            when (val decoded = UserStateFile.decode(text)) {
                is UserStateFile.Decoded.Invalid -> ImportResult.Invalid(decoded.reason)
                is UserStateFile.Decoded.Valid -> ImportResult.Imported(userData.merge(decoded.state), decoded.skipped)
            }
        }

    /** The fingerprints of the items that have one, and the IDs of those that do not. */
    private fun resolve(assetIds: List<String>): Pair<Set<Fingerprint>, List<String>> {
        val found =
            assetIds
                .distinct()
                .chunked(500)
                .flatMap { db.assetMetadataQueries.fingerprintsOf(it).executeAsList() }
                .associate { it.asset_id to Fingerprint(it.fingerprint) }
        return found.values.toSet() to assetIds.filterNot { it in found }
    }

    private fun AlbumResult.toChange() =
        when (this) {
            AlbumResult.Done -> AlbumChange.Done
            AlbumResult.NotFound -> AlbumChange.NotFound
        }

    private companion object {
        /** Far beyond any real export (about 150 bytes per choice). */
        const val MAX_IMPORT_BYTES = 32 * 1024 * 1024
    }
}

/** How many items a change applied to; [notReady] items have no metadata yet and were left out. */
data class ItemsChange(val changed: Int, val notReady: List<String>)

sealed interface CreateAlbumResult {
    data class Created(val albumId: String) : CreateAlbumResult

    data object InvalidName : CreateAlbumResult
}

enum class AlbumChange {
    Done,
    NotFound,
    InvalidName,
    NotReady,
}

data class AlbumItemsChange(val result: AlbumChange, val notReady: List<String>)

sealed interface ExportResult {
    data class Saved(val path: String, val marks: Int, val albums: Int) : ExportResult

    data class Failed(val reason: String) : ExportResult
}

sealed interface ImportResult {
    /** Merged; [skipped] malformed entries were left out. */
    data class Imported(val report: UserData.MergeReport, val skipped: Int) : ImportResult

    /** Not an export file this version can read. */
    data class Invalid(val reason: String) : ImportResult

    data class Unreadable(val reason: String) : ImportResult
}
