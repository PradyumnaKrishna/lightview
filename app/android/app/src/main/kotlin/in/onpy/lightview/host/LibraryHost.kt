// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.library.DayBucket
import `in`.onpy.lightview.engine.library.ItemQuery
import `in`.onpy.lightview.engine.library.TimelineItem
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

internal class LibraryHost(private val engine: EngineCalls, private val requests: ActivityRequests) : LibraryApi {
    override suspend fun moveToTrash(itemIds: List<String>, trashed: Boolean): Long =
        engine { trash(itemIds, trashed, requests::answered) }.toLong()

    override suspend fun trashed(): List<ItemMessage> = engine { trashed() }.map { it.toMessage() }

    override suspend fun phoneThumbnail(itemId: String, side: Long): ByteArray? =
        engine { phoneThumbnail(itemId, side.toInt()) }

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

    override suspend fun summary(ids: List<String>): SummaryMessage =
        engine {
            val s = library.summary(ids)
            SummaryMessage(
                s.items,
                s.videos,
                s.bytes,
                s.favorites,
                s.onPhone,
                s.first?.toEpochDay(),
                s.last?.toEpochDay(),
            )
        }

    override suspend fun itemsOf(ids: List<String>): List<ItemMessage> =
        engine { library.itemsOf(ids).map { it.toMessage() } }

    private fun ItemQueryMessage.toEngine(): ItemQuery =
        when (this) {
            is TimelineQueryMessage -> ItemQuery.Timeline
            is FavoritesQueryMessage -> ItemQuery.Favorites
            is ArchivedQueryMessage -> ItemQuery.Archived
            is HiddenQueryMessage -> ItemQuery.Hidden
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
            onPhone = onPhone,
        )
}

private fun DayBucket.toMessage() = DayMessage(day.toEpochDay(), count, signature)
