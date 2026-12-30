// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.browse.search.PhotoCollection
import `in`.onpy.lightview.engine.browse.timeline.DayBucket
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.browse.timeline.TimelineItem
import `in`.onpy.lightview.engine.source.TrashMove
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
import `in`.onpy.lightview.host.library.TrashMoveMessage
import java.time.LocalDate
import java.time.ZoneOffset

internal class LibraryHost(private val engine: EngineCalls, private val requests: ActivityRequests) : LibraryApi {
    override suspend fun moveToTrash(itemIds: List<String>, move: TrashMoveMessage): Long =
        engine { trash(itemIds, TrashMove.entries[move.ordinal], requests::answered) }.toLong()

    override suspend fun trashed(): List<ItemMessage> = engine { phoneItems.trashed() }.map { it.toMessage() }

    override suspend fun trashedPhoto(itemId: String): ByteArray? = engine { phoneItems.trashedPhoto(itemId) }

    override suspend fun phoneThumbnail(itemId: String, side: Long): ByteArray? =
        engine { phoneItems.thumbnail(itemId, side.toInt()) }

    override suspend fun days(query: ItemQueryMessage): List<DayMessage> =
        engine { timeline.days(query.toEngine()).map { it.toMessage() } }

    override suspend fun newestDays(items: Long): List<DayMessage> =
        engine { timeline.newestDays(items.toInt()).map { it.toMessage() } }

    override suspend fun between(query: ItemQueryMessage, fromDay: Long, untilDay: Long): List<ItemMessage> =
        engine {
            timeline
                .between(LocalDate.ofEpochDay(fromDay), LocalDate.ofEpochDay(untilDay), query.toEngine())
                .map { it.toMessage() }
        }

    override suspend fun summary(ids: List<String>): SummaryMessage =
        engine {
            val s = timeline.summary(ids)
            SummaryMessage(s.items, s.bytes, s.favorites, s.onPhone, s.archived, s.trashed)
        }

    override suspend fun itemsOf(ids: List<String>, archived: Boolean, trashed: Boolean): List<ItemMessage> =
        engine {
            val within =
                setOfNotNull(
                    PhotoCollection.Archive.takeIf { archived },
                    PhotoCollection.Trash.takeIf { trashed },
                )
            timeline.itemsOf(ids, within).map { it.toMessage() }
        }

    private fun ItemQueryMessage.toEngine(): ItemQuery =
        when (this) {
            is TimelineQueryMessage -> ItemQuery.Timeline
            is FavoritesQueryMessage -> ItemQuery.Favorites
            is ArchivedQueryMessage -> ItemQuery.Archived
            is HiddenQueryMessage -> ItemQuery.Hidden
            is FolderQueryMessage -> ItemQuery.Folder(sourceId, path)
            is PersonQueryMessage -> ItemQuery.Person(id)
        }
}

private fun DayBucket.toMessage() = DayMessage(day.toEpochDay(), count, signature)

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
        archived = isArchived,
        trashedUntil = trashedUntil?.toEpochMilli(),
    )
