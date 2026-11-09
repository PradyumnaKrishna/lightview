// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.AlbumResult
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The user's choices about items, as the app makes them: marks and albums (backups
 * carry them; see [Backups]). Items arrive as asset IDs and are resolved here to the
 * [Fingerprint]s choices are kept under; an item still waiting for metadata has
 * none yet and is reported back as not ready rather than failing the request.
 *
 * Nothing here writes to the library: choices live in `user.db`.
 */
class Choices internal constructor(
    private val db: CatalogDatabase,
    private val userData: UserData,
    /** Called after each change of choices: Drive sync sends it soon. */
    private val changed: () -> Unit = {},
) {
    /**
     * Sets or clears [mark] on the items; [ItemsChange.changed] names the ones whose mark
     * moved, so undoing touches exactly those (a favorite already set stays one).
     */
    suspend fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange =
        withContext(Dispatchers.IO) {
            val (found, notReady) = fingerprintsOf(assetIds)
            val fingerprints = found.values.toSet()
            val before = userData.marked(fingerprints, mark)
            userData.mark(fingerprints, mark, on)
            changed()
            ItemsChange(changed = found.filterValues { (it in before) != on }.keys.toList(), notReady = notReady)
        }

    suspend fun createAlbum(name: String): CreateAlbumResult =
        withContext(Dispatchers.IO) {
            val valid = AlbumName.parse(name) ?: return@withContext CreateAlbumResult.InvalidName
            CreateAlbumResult.Created(userData.createAlbum(valid).also { changed() })
        }

    suspend fun renameAlbum(albumId: String, name: String): AlbumChange =
        withContext(Dispatchers.IO) {
            val valid = AlbumName.parse(name) ?: return@withContext AlbumChange.InvalidName
            userData.renameAlbum(albumId, valid).also { changed() }.toChange()
        }

    suspend fun deleteAlbum(albumId: String): AlbumChange =
        withContext(Dispatchers.IO) {
            userData.deleteAlbum(albumId).also { changed() }.toChange()
        }

    suspend fun addToAlbum(albumId: String, assetIds: List<String>): AlbumItemsChange =
        withContext(Dispatchers.IO) {
            // Hidden items never join albums: they are left out and reported like ones not ready.
            val hidden =
                assetIds
                    .chunked(
                        CHUNK,
                    ).flatMapTo(mutableSetOf()) { db.userMirrorQueries.hiddenAmong(it).executeAsList() }
            val (fingerprints, notReady) = resolve(assetIds - hidden)
            AlbumItemsChange(
                userData.addToAlbum(albumId, fingerprints).also { changed() }.toChange(),
                notReady + hidden,
            )
        }

    suspend fun removeFromAlbum(albumId: String, assetIds: List<String>): AlbumItemsChange =
        withContext(Dispatchers.IO) {
            val (fingerprints, notReady) = resolve(assetIds)
            AlbumItemsChange(userData.removeFromAlbum(albumId, fingerprints).also { changed() }.toChange(), notReady)
        }

    /** Null goes back to the newest item. */
    suspend fun setAlbumCover(albumId: String, assetId: String?): AlbumChange =
        withContext(Dispatchers.IO) {
            val cover =
                assetId?.let {
                    resolve(listOf(it)).first.singleOrNull()
                        ?: return@withContext AlbumChange.NotReady
                }
            userData.setAlbumCover(albumId, cover).also { changed() }.toChange()
        }

    private fun resolve(assetIds: List<String>): Pair<Set<Fingerprint>, List<String>> =
        fingerprintsOf(assetIds).let { (found, notReady) -> found.values.toSet() to notReady }

    private fun fingerprintsOf(assetIds: List<String>): Pair<Map<String, Fingerprint>, List<String>> {
        val found =
            assetIds
                .distinct()
                .chunked(500)
                .flatMap { db.assetMetadataQueries.fingerprintsOf(it).executeAsList() }
                .associate { it.asset_id to Fingerprint(it.fingerprint) }
        return found to assetIds.filterNot { it in found }
    }

    private fun AlbumResult.toChange() =
        when (this) {
            AlbumResult.Done -> AlbumChange.Done
            AlbumResult.NotFound -> AlbumChange.NotFound
        }

    private companion object {
        /** Stays well under SQLite's bound-parameter limit. */
        const val CHUNK = 500
    }
}

data class ItemsChange(val changed: List<String>, val notReady: List<String>)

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
