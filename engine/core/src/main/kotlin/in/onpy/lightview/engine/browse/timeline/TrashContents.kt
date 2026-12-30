// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline

import `in`.onpy.lightview.engine.browse.search.TrashedItems
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.readUpTo

/**
 * The phone's items in Android's trash, of those the catalog knows. Android is asked each time: it empties its trash
 * by itself, and other apps fill it too.
 */
class TrashContents internal constructor(private val db: CatalogDatabase, private val media: PhoneMedia) :
    TrashedItems {
        /** The next to be deleted first; empty when access is gone. */
        internal fun items(): List<TimelineItem> {
            val until = media.trashed().orEmpty().mapKeys { (id, _) -> PhoneSource.locatorOf(id) }
            return until.keys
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
                        trashedUntil = until.getValue(it.locator),
                    )
                }.sortedWith(compareBy<TimelineItem> { it.trashedUntil }.thenByDescending { it.localDateTime })
        }

        override fun ids(): Set<String> = items().mapTo(HashSet()) { it.id }

        internal fun photo(assetId: String): ByteArray? {
            val file = db.sourceObjectQueries.phoneFilesOf(listOf(assetId)).executeAsOneOrNull() ?: return null
            return try {
                media.open(PhoneSource.idOf(file.locator)).use { it.readUpTo(0, Math.toIntExact(it.size)) }
            } catch (_: SourceException) {
                null
            }
        }
    }
