// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.library.DayBucket
import `in`.onpy.lightview.engine.library.ItemQuery
import `in`.onpy.lightview.engine.library.TimelineItem
import `in`.onpy.lightview.host.library.AlbumMessage
import `in`.onpy.lightview.host.library.AlbumQueryMessage
import `in`.onpy.lightview.host.library.ArchivedQueryMessage
import `in`.onpy.lightview.host.library.DayMessage
import `in`.onpy.lightview.host.library.FavoritesQueryMessage
import `in`.onpy.lightview.host.library.FolderQueryMessage
import `in`.onpy.lightview.host.library.HiddenQueryMessage
import `in`.onpy.lightview.host.library.ItemMessage
import `in`.onpy.lightview.host.library.ItemQueryMessage
import `in`.onpy.lightview.host.library.LibraryApi
import `in`.onpy.lightview.host.library.PersonQueryMessage
import `in`.onpy.lightview.host.library.SummaryMessage
import `in`.onpy.lightview.host.library.TimelineQueryMessage
import java.time.LocalDate
import java.time.ZoneOffset

internal class LibraryHost(private val engine: EngineCalls) : LibraryApi {
    override suspend fun days(query: ItemQueryMessage): List<DayMessage> =
        engine { library.days(query.toEngine()).map { it.toMessage() } }

    override suspend fun newestDays(items: Long): List<DayMessage> =
        engine { library.newestDays(items.toInt()).map { it.toMessage() } }

    override suspend fun between(query: ItemQueryMessage, fromDay: Long, untilDay: Long): List<ItemMessage> =
        engine {
            library
                .between(LocalDate.ofEpochDay(fromDay), LocalDate.ofEpochDay(untilDay), query.toEngine())
                .map { it.toMessage() }
        }

    override suspend fun albums(): List<AlbumMessage> =
        engine { library.albums().map { AlbumMessage(it.id, it.name, it.count, it.cover?.id) } }

    override suspend fun summary(ids: List<String>): SummaryMessage =
        engine {
            val s = library.summary(ids)
            SummaryMessage(s.items, s.videos, s.bytes, s.favorites, s.first?.toEpochDay(), s.last?.toEpochDay())
        }

    override suspend fun itemsOf(ids: List<String>): List<ItemMessage> =
        engine { library.itemsOf(ids).map { it.toMessage() } }

    private fun ItemQueryMessage.toEngine(): ItemQuery =
        when (this) {
            is TimelineQueryMessage -> ItemQuery.Timeline
            is FavoritesQueryMessage -> ItemQuery.Favorites
            is ArchivedQueryMessage -> ItemQuery.Archived
            is HiddenQueryMessage -> ItemQuery.Hidden
            is AlbumQueryMessage -> ItemQuery.Album(id)
            is FolderQueryMessage -> ItemQuery.Folder(sourceId, path)
            is PersonQueryMessage -> ItemQuery.Person(id)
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
