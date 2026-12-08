// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.util.Log
import `in`.onpy.lightview.engine.android.LightViewEngine.PhotoSearchOutcome
import `in`.onpy.lightview.engine.library.DayBucket
import `in`.onpy.lightview.engine.library.ItemQuery
import `in`.onpy.lightview.engine.library.MediaType
import `in`.onpy.lightview.engine.library.PlaceFilter
import `in`.onpy.lightview.engine.library.SearchQuery
import `in`.onpy.lightview.engine.library.TimelineItem
import `in`.onpy.lightview.engine.ml.PhotoSearch
import `in`.onpy.lightview.host.library.AlbumMessage
import `in`.onpy.lightview.host.library.DayMessage
import `in`.onpy.lightview.host.library.FacetMessage
import `in`.onpy.lightview.host.library.ItemMessage
import `in`.onpy.lightview.host.library.LibraryApi
import `in`.onpy.lightview.host.library.MediaTypeMessage
import `in`.onpy.lightview.host.library.PhotoSearchMessage
import `in`.onpy.lightview.host.library.PhotoSearchUnavailableMessage
import `in`.onpy.lightview.host.library.ScopeKind
import `in`.onpy.lightview.host.library.ScopeMessage
import `in`.onpy.lightview.host.library.SearchMessage
import `in`.onpy.lightview.host.library.SummaryMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneOffset

internal class LibraryHost(private val scope: CoroutineScope, private val engine: EngineCalls) : LibraryApi {
    override suspend fun days(scope: ScopeMessage): List<DayMessage> =
        engine { library.days(scope.toQuery()).map { it.toMessage() } }

    override suspend fun newestDays(items: Long): List<DayMessage> =
        engine { library.newestDays(items.toInt()).map { it.toMessage() } }

    override suspend fun between(scope: ScopeMessage, fromDay: Long, untilDay: Long): List<ItemMessage> =
        engine {
            library
                .between(LocalDate.ofEpochDay(fromDay), LocalDate.ofEpochDay(untilDay), scope.toQuery())
                .map { it.toMessage() }
        }

    override suspend fun albums(): List<AlbumMessage> =
        engine { library.albums().map { AlbumMessage(it.id, it.name, it.count, it.cover?.id) } }

    override suspend fun places(): List<FacetMessage> =
        engine { library.places().map { FacetMessage(it.city, it.count) } }

    override suspend fun cameras(): List<FacetMessage> =
        engine { library.cameras().map { FacetMessage(it.name, it.count) } }

    override suspend fun years(): List<Long> = engine { library.years().map { it.toLong() } }

    override suspend fun summary(ids: List<String>): SummaryMessage =
        engine {
            val s = library.summary(ids)
            SummaryMessage(s.items, s.videos, s.bytes, s.favorites, s.first?.toEpochDay(), s.last?.toEpochDay())
        }

    override suspend fun photoSearch(search: SearchMessage): PhotoSearchMessage {
        val query = search.toEngine()
        // An engine that won't open, or a search that throws, leaves Search showing why, not waiting.
        val outcome =
            try {
                engine { photoSearch(query) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LightView", "photo search failed", e)
                PhotoSearchOutcome.NotAvailable(PhotoSearch.Why.CantLoad)
            }
        return when (outcome) {
            is PhotoSearchOutcome.Ranked -> {
                PhotoSearchMessage(items = outcome.ids, indexingLeft = outcome.indexingLeft.toLong())
            }

            is PhotoSearchOutcome.NotAvailable -> {
                PhotoSearchMessage(unavailable = outcome.why.toMessage(), items = emptyList(), indexingLeft = 0)
            }
        }
    }

    override suspend fun itemsOf(ids: List<String>): List<ItemMessage> =
        engine { library.itemsOf(ids).map { it.toMessage() } }

    override fun prepareSearch() {
        scope.launch { engine { this.prepareSearch() } }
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

            ScopeKind.PERSON -> {
                ItemQuery.Person(personId!!)
            }

            ScopeKind.SEARCH -> {
                ItemQuery.Search(search!!.toEngine())
            }
        }

    private fun SearchMessage.toEngine() =
        SearchQuery(
            text = words,
            from = fromDay?.let(LocalDate::ofEpochDay),
            to = untilDay?.let { LocalDate.ofEpochDay(it - 1) },
            types = types.map { it.toEngine() }.toSet(),
            camera = camera,
            // A city alone matches it in any region and country.
            place = place?.let { PlaceFilter(it, null, null) },
            people = people.orEmpty().toSet(),
        )

    private fun PhotoSearch.Why.toMessage() =
        when (this) {
            PhotoSearch.Why.Off -> PhotoSearchUnavailableMessage.OFF
            PhotoSearch.Why.NeedsDownload -> PhotoSearchUnavailableMessage.NEEDS_DOWNLOAD
            PhotoSearch.Why.Downloading -> PhotoSearchUnavailableMessage.DOWNLOADING
            PhotoSearch.Why.CantLoad -> PhotoSearchUnavailableMessage.CANT_LOAD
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

private fun DayBucket.toMessage() = DayMessage(day.toEpochDay(), count, signature)
