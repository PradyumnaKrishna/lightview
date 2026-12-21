// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline

import `in`.onpy.lightview.engine.browse.PhoneDisplay
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.source.PhoneSource
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** The phone's own items as the app shows them: their tiles, and those in Android's trash. */
class PhoneItems internal constructor(
    private val db: CatalogDatabase,
    private val media: PhoneMedia,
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

    /** The phone's items in Android's trash, newest first; empty when access is gone. */
    suspend fun trashed(): List<TimelineItem> =
        withContext(io) {
            media
                .trashedIds()
                .orEmpty()
                .map(PhoneSource::locatorOf)
                .chunked(IN_CHUNK)
                .flatMap { db.sourceObjectQueries.trashedItems(it).executeAsList() }
                .map {
                    TimelineItem(
                        id = it.id,
                        isVideo = it.kind == MediaKind.Video,
                        localDateTime = wallClock(it.local_date_time),
                        name = it.name,
                        durationMs = it.duration_ms,
                        width = it.width,
                        height = it.height,
                        orientation = it.orientation,
                        isMotionPhoto = false,
                        isLivePhoto = false,
                        thumbnailPath = null,
                        isFavorite = false,
                        markable = false,
                        onPhone = true,
                    )
                }.sortedByDescending { it.localDateTime }
        }
}
