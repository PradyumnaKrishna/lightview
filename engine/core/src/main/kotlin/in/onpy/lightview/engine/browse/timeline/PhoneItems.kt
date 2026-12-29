// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline

import `in`.onpy.lightview.engine.browse.PhoneDisplay
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.source.PhoneSource
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** The phone's own items as the app shows them: their tiles, and those in Android's trash. */
class PhoneItems internal constructor(
    private val db: CatalogDatabase,
    private val trash: TrashContents,
    private val display: PhoneDisplay,
    private val io: CoroutineContext,
) {
    /** The tile of a phone item, in Android's trash too, as JPEG; null for anything else or when there is none. */
    suspend fun thumbnail(assetId: String, side: Int): ByteArray? =
        withContext(io) {
            db.sourceObjectQueries.phoneTileOf(assetId).executeAsOneOrNull()?.let {
                display.thumbnail(
                    PhoneSource.idOf(it.locator),
                    side,
                    it.orientation?.toInt(),
                    frontCamera = it.lens?.contains("front", ignoreCase = true) == true,
                )
            }
        }

    /** The file of a photo in Android's trash; null when it is gone. */
    suspend fun trashedPhoto(assetId: String): ByteArray? = withContext(io) { trash.photo(assetId) }

    /** The phone's items in Android's trash, the next to be deleted first; empty when access is gone. */
    suspend fun trashed(): List<TimelineItem> = withContext(io) { trash.items() }
}
