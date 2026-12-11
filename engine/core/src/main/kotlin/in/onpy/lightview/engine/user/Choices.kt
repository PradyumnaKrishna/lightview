// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An item still waiting for metadata has no [Fingerprint] to key choices by yet, so it is reported
 * back as not ready rather than failing the request.
 */
class Choices(
    private val db: CatalogDatabase,
    private val userData: UserData,
    private val changed: () -> Unit = {},
    private val unarchived: () -> Unit = {},
) {
    /**
     * [ItemsChange.changed] names only the items whose mark moved, so undoing touches exactly those.
     * Only an item that left the archive calls `unarchived`: it is the one change that has kept data
     * to bring back.
     */
    suspend fun setMark(assetIds: List<String>, mark: Mark, on: Boolean): ItemsChange =
        withContext(Dispatchers.IO) {
            val (found, notReady) = fingerprintsOf(assetIds)
            val fingerprints = found.values.toSet()
            val before = userData.marked(fingerprints, mark)
            userData.mark(fingerprints, mark, on)
            val moved = found.filterValues { (it in before) != on }.keys.toList()
            changed()
            if (mark == Mark.Archived && !on && moved.isNotEmpty()) unarchived()
            ItemsChange(changed = moved, notReady = notReady)
        }

    private fun fingerprintsOf(assetIds: List<String>): Pair<Map<String, Fingerprint>, List<String>> {
        val found =
            assetIds
                .distinct()
                .chunked(500)
                .flatMap { db.assetMetadataQueries.fingerprintsOf(it).executeAsList() }
                .associate { it.asset_id to Fingerprint(it.fingerprint) }
        return found to assetIds.filterNot { it in found }
    }
}

data class ItemsChange(val changed: List<String>, val notReady: List<String>)
