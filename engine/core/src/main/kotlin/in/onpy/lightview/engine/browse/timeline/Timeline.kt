// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.timeline
import app.cash.sqldelight.coroutines.asFlow
import `in`.onpy.lightview.engine.browse.search.Clause
import `in`.onpy.lightview.engine.browse.search.Filter
import `in`.onpy.lightview.engine.browse.search.PhotoCollection
import `in`.onpy.lightview.engine.browse.search.SearchIndex
import `in`.onpy.lightview.engine.browse.search.collections
import `in`.onpy.lightview.engine.catalog.db.Browse_item
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Days
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.db.DAY_MILLIS
import `in`.onpy.lightview.engine.data.db.IN_CHUNK
import `in`.onpy.lightview.engine.data.db.SHOWN_MARK
import `in`.onpy.lightview.engine.data.db.TableChanges
import `in`.onpy.lightview.engine.data.db.startMillis
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.smart.people.PersonMoves
import `in`.onpy.lightview.engine.source.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.coroutines.CoroutineContext

/**
 * Times are wall-clock capture times, so a photo taken at 23:30 in Paris is in that evening's
 * day wherever the phone is now.
 */
class Timeline internal constructor(
    private val db: CatalogDatabase,
    private val files: PreviewFiles,
    private val moves: PersonMoves = PersonMoves(),
    private val searchIndex: SearchIndex = SearchIndex(db, moves),
    private val trash: TrashContents? = null,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    private val written =
        TableChanges(db.browseQueries.days(SHOWN_MARK, null, null, null, null), db.peopleQueries.persons())

    private val hurried = MutableStateFlow(0L)

    /** Moves when what the grids show may have changed, whether or not anyone collects [changes]. */
    internal val generation: Long get() = written.count

    suspend fun days(query: ItemQuery = ItemQuery.Timeline): List<DayBucket> =
        withContext(io) {
            when (query) {
                is ItemQuery.Search -> {
                    searchIndex
                        .shown(query.chosen, tiles = true)
                        .groupBy { it.day }
                        .map { (day, rows) ->
                            // Moves when a tile does (a favourite, a new thumbnail), as the SQL days do.
                            val signature = rows.fold(0L) { h, r -> h * 31 + (r.id + r.tile).hashCode() }
                            DayBucket(day, rows.size.toLong(), signature)
                        }
                }

                is ItemQuery.Scope -> {
                    scoped(query, moves) { (mark, sourceId, path, person) ->
                        db.browseQueries
                            .days(mark, sourceId, path, person, null)
                            .executeAsList()
                            .map(Days::toBucket)
                    }
                }
            }
        }

    /** Enough days for a first screen, at a fraction of [days]' cost on a large library. */
    suspend fun newestDays(items: Int): List<DayBucket> =
        withContext(io) {
            require(items > 0) { "items $items" }
            // From the start of that item's day (wall-clock millis read as UTC), so every day is whole.
            val since =
                db.browseQueries
                    .timelineTimeAt(items - 1L)
                    .executeAsOneOrNull()
                    ?.let { Math.floorDiv(it, DAY_MILLIS) * DAY_MILLIS }
            db.browseQueries
                .days(SHOWN_MARK, null, null, null, since)
                .executeAsList()
                .map(Days::toBucket)
        }

    /** What was just written shows without waiting out the pace of [changes]: the user is looking for it. */
    internal fun showNow() = hurried.update { it + 1 }

    /**
     * [generation], the current one first, then as it moves. After a quiet time a change is told at once; the
     * next waits for [every], so that a stage at work doesn't have the grids read without end. [showNow] cuts
     * that wait short, but not twice in a row, as a copy of many files asks for each.
     *
     * Fetch on each emission: no change can fall between the fetch and the subscription.
     */
    fun changes(every: Duration = Duration.ofSeconds(1)): Flow<Long> =
        flow {
            var told: Long? = null
            var cutShort = false
            combine(
                db.browseQueries.days(SHOWN_MARK, null, null, null, null).asFlow(),
                db.peopleQueries.persons().asFlow(),
            ) { _, _ -> }
                .conflate()
                .collect {
                    val opening = told == null
                    if (!opening) delay(SETTLE.toMillis())
                    val hurriedBefore = hurried.value
                    val now = generation
                    if (now == told) return@collect
                    told = now
                    emit(now)
                    // What the grids open with is no change, so it holds back none.
                    if (opening) return@collect
                    if (cutShort) {
                        delay(every.toMillis())
                        cutShort = false
                    } else {
                        cutShort = withTimeoutOrNull(every.toMillis()) { hurried.first { it != hurriedBefore } } != null
                    }
                }
        }

    /** [until] is excluded. */
    suspend fun between(from: LocalDate, until: LocalDate, query: ItemQuery = ItemQuery.Timeline): List<TimelineItem> =
        withContext(io) {
            when (query) {
                is ItemQuery.Search -> {
                    if (!until.isAfter(from)) return@withContext emptyList()
                    val window = Clause(Filter.Days(from, until.minusDays(1)))
                    itemsNow(searchIndex.shown(query.chosen + window).map { it.id }, query.chosen.collections())
                }

                is ItemQuery.Scope -> {
                    scoped(query, moves) { (mark, sourceId, path, person) ->
                        db.browseQueries
                            .inRange(
                                mark,
                                sourceId,
                                path,
                                person,
                                from.startMillis(),
                                until.startMillis(),
                            ).executeAsList()
                            .toItems(db, files)
                    }
                }
            }
        }

    suspend fun summary(ids: Collection<String>): SelectionSummary =
        withContext(io) {
            ids.chunked(IN_CHUNK).map { db.browseQueries.summaryOf(it).executeAsOne() }.let { parts ->
                val present = parts.sumOf { it.items }
                val trashed =
                    if (present < ids.size) trash?.ids().orEmpty().let { gone -> ids.count { it in gone } } else 0
                SelectionSummary(
                    items = present + trashed,
                    bytes = parts.sumOf { it.bytes ?: 0L },
                    favorites = parts.sumOf { it.favorites ?: 0L },
                    onPhone = parts.sumOf { it.on_phone ?: 0L },
                    archived = parts.sumOf { it.archived ?: 0L },
                    trashed = trashed.toLong(),
                )
            }
        }

    internal suspend fun items(query: ItemQuery, offset: Long = 0, limit: Long = PAGE): List<TimelineItem> =
        withContext(io) {
            when (query) {
                is ItemQuery.Search -> {
                    val page = searchIndex.browse(query.chosen).drop(offset.toInt()).take(limit.toInt())
                    itemsNow(page, query.chosen.collections())
                }

                is ItemQuery.Scope -> {
                    scoped(query, moves) { (mark, sourceId, path, person) ->
                        db.browseQueries
                            .scoped(mark, sourceId, path, person, limit, offset)
                            .executeAsList()
                            .toItems(db, files)
                    }
                }
            }
        }

    internal suspend fun count(query: ItemQuery): Long =
        withContext(io) {
            when (query) {
                is ItemQuery.Search -> {
                    searchIndex.browse(query.chosen).size.toLong()
                }

                is ItemQuery.Scope -> {
                    scoped(query, moves) { (mark, sourceId, path, person) ->
                        db.browseQueries.scopedCount(mark, sourceId, path, person).executeAsOne()
                    }
                }
            }
        }

    /**
     * In [ids]' order, leaving out items hidden or gone since, and those archived or in the trash unless [within], what
     * the search that found them looked in, names where they are.
     */
    suspend fun itemsOf(ids: List<String>, within: Set<PhotoCollection> = emptySet()): List<TimelineItem> =
        withContext(io) { itemsNow(ids, within) }

    private fun itemsNow(ids: List<String>, within: Set<PhotoCollection>): List<TimelineItem> {
        val found =
            ids
                .chunked(IN_CHUNK)
                .flatMap { db.browseQueries.shownWithIds(it, PhotoCollection.Archive in within).executeAsList() }
                .toItems(db, files)
                .associateBy { it.id }
        val trashed =
            if (PhotoCollection.Trash in within && found.size < ids.size) {
                trash?.items().orEmpty().associateBy { it.id }
            } else {
                emptyMap()
            }
        return ids.mapNotNull { found[it] ?: trashed[it] }
    }

    private companion object {
        /** A new photo is several writes, its row and then its details, which the grids read once. */
        val SETTLE: Duration = Duration.ofMillis(100)
    }
}

private data class ScopeArgs(
    val mark: String = SHOWN_MARK,
    val sourceId: Long? = null,
    val path: String? = null,
    val person: String? = null,
)

private fun <T> scoped(query: ItemQuery.Scope, moves: PersonMoves, read: (ScopeArgs) -> T): T =
    when (query) {
        ItemQuery.Timeline -> read(ScopeArgs())
        is ItemQuery.Folder -> read(ScopeArgs(sourceId = query.sourceId, path = query.path))
        ItemQuery.Favorites -> read(ScopeArgs(Mark.Favorite.dbValue))
        ItemQuery.Archived -> read(ScopeArgs(Mark.Archived.dbValue))
        ItemQuery.Hidden -> read(ScopeArgs(Mark.Hidden.dbValue))
        is ItemQuery.Person -> moves.read { moved, _ -> read(ScopeArgs(person = moved[query.id] ?: query.id)) }
    }

private const val PAGE = 256L

private fun List<Browse_item>.toItems(db: CatalogDatabase, files: PreviewFiles): List<TimelineItem> {
    val phone =
        db.librarySourceQueries
            .onPhone()
            .executeAsList()
            .toSet()
    return map { it.toItem(onPhone = it.source_id in phone, files) }
}

private fun Browse_item.toItem(onPhone: Boolean, files: PreviewFiles) =
    TimelineItem(
        id = id,
        isVideo = kind == MediaKind.Video,
        localDateTime = wallClock(local_date_time),
        name = name,
        durationMs = duration_ms,
        width = width,
        height = height,
        orientation = orientation,
        isMotionPhoto = motion_video_length != null,
        isLivePhoto = live_video,
        thumbnailPath = thumb_tier?.let { files.thumbnail(content_key, it, thumb_version!!).path },
        isFavorite = favorite,
        markable = fingerprint != null,
        onPhone = onPhone,
        isArchived = archived,
    )

internal fun wallClock(millis: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC)

/** [signature] moves when anything the day's tiles show changes; a collision is about one in a million. */
data class DayBucket(val day: LocalDate, val count: Long, val signature: Long)

data class SelectionSummary(
    val items: Long,
    val bytes: Long,
    val favorites: Long,
    /** The phone's own: they go to the Trash, where the others are archived. */
    val onPhone: Long = 0,
    val archived: Long = 0,
    /** In Android's trash: they can only be restored or deleted, and count in [items] alone. */
    val trashed: Long = 0,
)

internal fun turned(orientation: Long?): Boolean = (orientation ?: 1) in 5..8

data class TimelineItem(
    val id: String,
    val isVideo: Boolean,
    val localDateTime: LocalDateTime,
    val name: String,
    val durationMs: Long?,
    val width: Long?,
    val height: Long?,
    val orientation: Long?,
    val isMotionPhoto: Boolean,
    val isLivePhoto: Boolean,
    val thumbnailPath: String?,
    val isFavorite: Boolean,
    val markable: Boolean,
    /** Read where it is on the phone: its tile and pixels come from Android, not from files of ours. */
    val onPhone: Boolean = false,
    val isArchived: Boolean = false,
    /** In Android's trash until then, when Android deletes it. */
    val trashedUntil: Instant? = null,
) {
    val turned: Boolean get() = turned(orientation)

    val shownWidth: Long? get() = if (turned) height else width

    val shownHeight: Long? get() = if (turned) width else height
}

sealed interface ItemQuery {
    sealed interface Scope : ItemQuery

    data object Timeline : Scope

    data class Folder(val sourceId: Long, val path: String) : Scope

    data object Favorites : Scope

    data object Archived : Scope

    /** The app shows these only after the device credential. */
    data object Hidden : Scope

    /** An ID that was merged or named resolves to where it moved. */
    data class Person(val id: String) : Scope

    /** The photos [chosen] keep, by date: the clauses' photos, without a search's tiers. */
    data class Search(val chosen: List<Clause>) : ItemQuery
}

private fun Days.toBucket() = DayBucket(LocalDate.parse(day!!), count, signature)
