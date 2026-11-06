// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.library.ItemQuery
import `in`.onpy.lightview.engine.library.MediaType
import `in`.onpy.lightview.engine.library.PlaceFilter
import `in`.onpy.lightview.engine.library.SearchQuery
import `in`.onpy.lightview.engine.library.TimelineItem
import `in`.onpy.lightview.host.library.AlbumMessage
import `in`.onpy.lightview.host.library.DayMessage
import `in`.onpy.lightview.host.library.FacetMessage
import `in`.onpy.lightview.host.library.FolderKeyMessage
import `in`.onpy.lightview.host.library.FolderMessage
import `in`.onpy.lightview.host.library.ItemMessage
import `in`.onpy.lightview.host.library.LibraryApi
import `in`.onpy.lightview.host.library.MediaTypeMessage
import `in`.onpy.lightview.host.library.ScopeKind
import `in`.onpy.lightview.host.library.ScopeMessage
import `in`.onpy.lightview.host.library.SummaryMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneOffset

/** Browsing over contract v2: maps scopes to the engine's [ItemQuery] and its items to tiles. */
internal class LibraryHost(private val engine: () -> LightViewEngine) : LibraryApi {
    private suspend fun <T> io(work: suspend () -> T): T = withContext(Dispatchers.IO) { work() }

    override suspend fun days(scope: ScopeMessage): List<DayMessage> =
        io { engine().library.days(scope.toQuery()).map { DayMessage(it.day.toEpochDay(), it.count, it.signature) } }

    override suspend fun between(scope: ScopeMessage, fromDay: Long, untilDay: Long): List<ItemMessage> =
        io {
            engine()
                .library
                .between(LocalDate.ofEpochDay(fromDay), LocalDate.ofEpochDay(untilDay), scope.toQuery())
                .map { it.toMessage() }
        }

    override suspend fun albums(): List<AlbumMessage> =
        io { engine().library.albums().map { AlbumMessage(it.id, it.name, it.count, it.cover?.id) } }

    override suspend fun places(): List<FacetMessage> =
        io {
            engine().library.places().map { FacetMessage(it.city, it.count) }
        }

    override suspend fun cameras(): List<FacetMessage> =
        io {
            engine().library.cameras().map { FacetMessage(it.name, it.count) }
        }

    override suspend fun years(): List<Long> = io { engine().library.years().map { it.toLong() } }

    override suspend fun folders(folder: FolderKeyMessage?): List<FolderMessage> =
        io {
            engine().library.folders(folder?.sourceId, folder?.path.orEmpty()).map {
                FolderMessage(FolderKeyMessage(it.sourceId, it.path), it.name, it.items)
            }
        }

    override suspend fun summary(ids: List<String>): SummaryMessage =
        io {
            val s = engine().library.summary(ids)
            SummaryMessage(s.items, s.videos, s.bytes, s.favorites, s.first?.toEpochDay(), s.last?.toEpochDay())
        }

    private fun ScopeMessage.toQuery(): ItemQuery =
        when (kind) {
            ScopeKind.TIMELINE -> {
                ItemQuery.Timeline
            }

            ScopeKind.FAVORITES -> {
                ItemQuery.Favorites
            }

            ScopeKind.ARCHIVED -> {
                ItemQuery.Archived
            }

            ScopeKind.HIDDEN -> {
                ItemQuery.Hidden
            }

            ScopeKind.ALBUM -> {
                ItemQuery.Album(albumId!!)
            }

            ScopeKind.FOLDER -> {
                ItemQuery.Folder(folder!!.sourceId, folder!!.path)
            }

            ScopeKind.SEARCH -> {
                search!!.let { s ->
                    ItemQuery.Search(
                        SearchQuery(
                            text = s.words,
                            from = s.fromDay?.let(LocalDate::ofEpochDay),
                            to = s.untilDay?.let { LocalDate.ofEpochDay(it - 1) },
                            types = s.types.map { it.toEngine() }.toSet(),
                            camera = s.camera,
                            // A city alone matches it in any region and country.
                            place = s.place?.let { PlaceFilter(it, null, null) },
                        ),
                    )
                }
            }
        }

    private fun MediaTypeMessage.toEngine() =
        when (this) {
            MediaTypeMessage.PHOTOS -> MediaType.Photo
            MediaTypeMessage.VIDEOS -> MediaType.Video
            MediaTypeMessage.MOTION_PHOTOS -> MediaType.MotionPhoto
            MediaTypeMessage.LIVE_PHOTOS -> MediaType.LivePhoto
            MediaTypeMessage.RAW -> MediaType.Raw
            MediaTypeMessage.SCREENSHOTS -> MediaType.Screenshot
            MediaTypeMessage.PANORAMAS -> MediaType.Panorama
        }

    private fun TimelineItem.toMessage() =
        ItemMessage(
            id = id,
            isVideo = isVideo,
            capturedAt = localDateTime.toInstant(ZoneOffset.UTC).toEpochMilli(),
            width = shownWidth ?: 0,
            height = shownHeight ?: 0,
            durationMs = durationMs,
            isFavorite = isFavorite,
            markable = markable,
            isMotionPhoto = isMotionPhoto,
            isLivePhoto = isLivePhoto,
            thumbnailPath = thumbnailPath,
        )
}
