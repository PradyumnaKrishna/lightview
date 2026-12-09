// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import app.cash.sqldelight.coroutines.asFlow
import `in`.onpy.lightview.engine.catalog.DAY_MILLIS
import `in`.onpy.lightview.engine.catalog.IN_CHUNK
import `in`.onpy.lightview.engine.catalog.db.AlbumCovers
import `in`.onpy.lightview.engine.catalog.db.Browse_item
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Days
import `in`.onpy.lightview.engine.catalog.db.VisibleFaces
import `in`.onpy.lightview.engine.catalog.db.VisibleFacesOf
import `in`.onpy.lightview.engine.catalog.startMillis
import `in`.onpy.lightview.engine.metadata.UnreadableCause
import `in`.onpy.lightview.engine.ml.PersonMoves
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.Previews
import `in`.onpy.lightview.engine.search.CameraCount
import `in`.onpy.lightview.engine.search.Clause
import `in`.onpy.lightview.engine.search.Filter
import `in`.onpy.lightview.engine.search.PlaceCount
import `in`.onpy.lightview.engine.search.SearchIndex
import `in`.onpy.lightview.engine.search.shortNames
import `in`.onpy.lightview.engine.source.MediaKind
import `in`.onpy.lightview.engine.user.FaceBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Times are wall-clock capture times, so a photo taken at 23:30 in Paris is in that evening's
 * day wherever the phone is now.
 */
class Library(
    private val db: CatalogDatabase,
    private val files: PreviewFiles,
    private val moves: PersonMoves = PersonMoves(),
    private val searchIndex: SearchIndex = SearchIndex(db, moves),
) {
    private companion object {
        const val PAGE = 256L

        /** Matches the face model's size bar: smaller faces never build a group People shows. */
        const val SMALL_FACE = 40
    }

    suspend fun days(query: ItemQuery = ItemQuery.Timeline): List<DayBucket> =
        withContext(Dispatchers.IO) {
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
                    scoped(query) { (shelf, folder, album, person) ->
                        db.browseQueries
                            .days(shelf.stored, folder?.first, folder?.second, album, person, null)
                            .executeAsList()
                            .map(Days::toBucket)
                    }
                }
            }
        }

    /** Enough days for a first screen, at a fraction of [days]' cost on a large library. */
    suspend fun newestDays(items: Int): List<DayBucket> =
        withContext(Dispatchers.IO) {
            require(items > 0) { "items $items" }
            // From the start of that item's day (wall-clock millis read as UTC), so every day is whole.
            val since =
                db.browseQueries
                    .timelineTimeAt(items - 1L)
                    .executeAsOneOrNull()
                    ?.let { Math.floorDiv(it, DAY_MILLIS) * DAY_MILLIS }
            db.browseQueries
                .days(Shelf.Timeline.stored, null, null, null, null, since)
                .executeAsList()
                .map(Days::toBucket)
        }

    /** Fetch on each emission: no change can fall between the fetch and the subscription. */
    fun changes(every: Duration = Duration.ofSeconds(1)): Flow<Unit> =
        flow {
            // Each query's first emission is the current state, not a change, so a page loads once.
            combine(
                db.browseQueries.days(Shelf.Timeline.stored, null, null, null, null, null).asFlow(),
                db.browseQueries.albums().asFlow(),
                db.peopleQueries.persons().asFlow(),
            ) { _, _, _ -> }
                .conflate()
                .collect {
                    emit(Unit)
                    delay(every.toMillis())
                }
        }

    /** Read together so people and their moves agree. */
    fun peopleShown(every: Duration = Duration.ofSeconds(1)): Flow<PeopleShown> =
        flow {
            db.peopleQueries
                .changes()
                .asFlow()
                .conflate()
                .collect {
                    val seen = moves.changes.value
                    emit(
                        withContext(Dispatchers.IO) {
                            moves.read {
                                moved,
                                changes,
                                ->
                                PeopleShown(peopleNow(), moved, changes)
                            }
                        },
                    )
                    withTimeoutOrNull(every.toMillis()) { moves.changes.first { it != seen } }
                }
        }

    /** [until] is excluded. */
    suspend fun between(from: LocalDate, until: LocalDate, query: ItemQuery = ItemQuery.Timeline): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            when (query) {
                is ItemQuery.Search -> {
                    if (!until.isAfter(from)) return@withContext emptyList()
                    val window = Clause(Filter.Days(from, until.minusDays(1)))
                    shown(searchIndex.shown(query.chosen + window).map { it.id }).map { it.toItem() }
                }

                is ItemQuery.Scope -> {
                    scoped(query) { (shelf, folder, album, person) ->
                        db.browseQueries
                            .inRange(
                                shelf.stored,
                                folder?.first,
                                folder?.second,
                                album,
                                person,
                                from.startMillis(),
                                until.startMillis(),
                            ).executeAsList()
                            .map { it.toItem() }
                    }
                }
            }
        }

    suspend fun summary(ids: Collection<String>): SelectionSummary =
        withContext(Dispatchers.IO) {
            ids.chunked(IN_CHUNK).map { db.browseQueries.summaryOf(it).executeAsOne() }.let { parts ->
                SelectionSummary(
                    items = parts.sumOf { it.items },
                    videos = parts.sumOf { it.videos ?: 0L },
                    bytes = parts.sumOf { it.bytes ?: 0L },
                    favorites = parts.sumOf { it.favorites ?: 0L },
                    first = parts.mapNotNull { it.first }.minOrNull()?.let { wallClock(it).toLocalDate() },
                    last = parts.mapNotNull { it.last }.maxOrNull()?.let { wallClock(it).toLocalDate() },
                )
            }
        }

    suspend fun years(): List<Int> =
        withContext(Dispatchers.IO) {
            db.browseQueries
                .years()
                .executeAsList()
                .mapNotNull { it?.toInt() }
        }

    suspend fun items(query: ItemQuery, offset: Long = 0, limit: Long = PAGE): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            when (query) {
                is ItemQuery.Search -> {
                    shown(searchIndex.browse(query.chosen).drop(offset.toInt()).take(limit.toInt())).map { it.toItem() }
                }

                is ItemQuery.Scope -> {
                    scoped(query) { (shelf, folder, album, person) ->
                        db.browseQueries
                            .scoped(shelf.stored, folder?.first, folder?.second, album, person, limit, offset)
                            .executeAsList()
                            .map { it.toItem() }
                    }
                }
            }
        }

    suspend fun count(query: ItemQuery): Long =
        withContext(Dispatchers.IO) {
            when (query) {
                is ItemQuery.Search -> {
                    searchIndex.browse(query.chosen).size.toLong()
                }

                is ItemQuery.Scope -> {
                    scoped(query) { (shelf, folder, album, person) ->
                        db.browseQueries
                            .scopedCount(
                                shelf.stored,
                                folder?.first,
                                folder?.second,
                                album,
                                person,
                            ).executeAsOne()
                    }
                }
            }
        }

    /** Which of a scope's photos Browse.sq's `:mark` keeps: [Any], every one shown. */
    private enum class Shelf(val stored: String) {
        Timeline("timeline"),
        Favorites("favorite"),
        Archived("archived"),
        Hidden("hidden"),
        Any(""),
    }

    private data class ScopeArgs(
        val shelf: Shelf,
        val folder: Pair<Long, String>? = null,
        val album: String? = null,
        val person: String? = null,
    )

    private fun <T> scoped(query: ItemQuery.Scope, read: (ScopeArgs) -> T): T =
        when (query) {
            ItemQuery.Timeline -> {
                read(ScopeArgs(Shelf.Timeline))
            }

            is ItemQuery.Folder -> {
                read(ScopeArgs(Shelf.Any, folder = query.sourceId to query.path))
            }

            ItemQuery.Favorites -> {
                read(ScopeArgs(Shelf.Favorites))
            }

            ItemQuery.Archived -> {
                read(ScopeArgs(Shelf.Archived))
            }

            ItemQuery.Hidden -> {
                read(ScopeArgs(Shelf.Hidden))
            }

            is ItemQuery.Album -> {
                read(ScopeArgs(Shelf.Any, album = query.id))
            }

            is ItemQuery.Person -> {
                moves.read { moved, _ ->
                    read(
                        ScopeArgs(
                            Shelf.Any,
                            person =
                                moved[query.id] ?: query.id,
                        ),
                    )
                }
            }
        }

    suspend fun albums(): List<AlbumSummary> =
        withContext(Dispatchers.IO) {
            db.transactionWithResult {
                val covers =
                    db.browseQueries
                        .albumCovers()
                        .executeAsList()
                        .associate { it.album_id to it.toItem() }
                db.browseQueries.albums().executeAsList().map { album ->
                    AlbumSummary(id = album.id, name = album.name, count = album.count, cover = covers[album.id])
                }
            }
        }

    suspend fun people(): List<PersonSummary> = withContext(Dispatchers.IO) { peopleNow() }

    private fun peopleNow(): List<PersonSummary> {
        val faces =
            db.peopleQueries
                .visibleFaces()
                .executeAsList()
                .groupBy { it.person_id!! }
        val persons = db.peopleQueries.persons().executeAsList()
        val short = shortNames(persons.filter { it.hidden == 0L && it.id in faces }.mapNotNull { it.name })
        return persons
            .mapNotNull { p ->
                val shown = faces[p.id].orEmpty()
                if (shown.isEmpty()) return@mapNotNull null
                val cover =
                    shown.firstOrNull { it.face_key == p.cover }
                        ?: shown.maxWith(compareBy<VisibleFaces>({ it.score }).thenByDescending { it.face_key })
                PersonSummary(
                    id = p.id,
                    name = p.name,
                    shortName = p.name?.let { short[it] ?: it },
                    hidden = p.hidden != 0L,
                    cover = ItemFace(cover.item_id!!, cover.face_key, cover.x0, cover.y0, cover.x1, cover.y1),
                    photos = shown.distinctBy { it.fingerprint }.size,
                )
            }.sortedWith(compareBy({ it.name == null }, { -it.photos }, { it.name.orEmpty() }, { it.id }))
    }

    suspend fun personFaces(personId: String): List<ItemFace> =
        withContext(Dispatchers.IO) {
            db.peopleQueries
                .visibleFacesOf(moves.resolve(personId))
                .executeAsList()
                .sortedWith(compareByDescending<VisibleFacesOf> { it.score }.thenBy { it.face_key })
                .map { ItemFace(it.item_id!!, it.face_key, it.x0, it.y0, it.x1, it.y1) }
        }

    suspend fun facesWithKeys(keys: List<String>): List<ItemFace> =
        withContext(Dispatchers.IO) {
            val found =
                keys
                    .distinct()
                    .chunked(IN_CHUNK)
                    .flatMap { db.peopleQueries.visibleFacesWithKeys(it).executeAsList() }
                    .associateBy { it.face_key }
            keys.mapNotNull { k -> found[k]?.let { ItemFace(it.item_id!!, it.face_key, it.x0, it.y0, it.x1, it.y1) } }
        }

    /** Small faces are measured on the master, as analysis measures them. */
    suspend fun facesIn(itemId: String): List<FaceInItem> =
        withContext(Dispatchers.IO) {
            val rows = db.peopleQueries.facesIn(itemId).executeAsList()
            val widest = rows.maxOfOrNull { it.x1 - it.x0 } ?: 0
            rows.map {
                // The master is the photo shrunk to MASTER_LONG_EDGE on its longer side, never grown.
                val turned = turned(it.orientation)
                val w = (if (turned) it.height else it.width) ?: Previews.MASTER_LONG_EDGE.toLong()
                val h = (if (turned) it.width else it.height) ?: Previews.MASTER_LONG_EDGE.toLong()
                val long = maxOf(w, h, 1)
                val side = maxOf((it.x1 - it.x0) * w, (it.y1 - it.y0) * h) / FaceBox.SCALE
                val onMaster = side * minOf(long, Previews.MASTER_LONG_EDGE.toLong()) / long
                FaceInItem(
                    face = ItemFace(itemId, it.face_key, it.x0, it.y0, it.x1, it.y1),
                    personId = it.person_id,
                    name = it.name,
                    personHidden = it.person_hidden == 1L,
                    atBack = it.name == null && (onMaster < SMALL_FACE || (it.x1 - it.x0) * 2 < widest),
                )
            }
        }

    /** In [ids]' order, leaving out items hidden or gone since. */
    suspend fun itemsOf(ids: List<String>): List<TimelineItem> =
        withContext(Dispatchers.IO) { shown(ids).map { it.toItem() } }

    private fun shown(ids: List<String>): List<Browse_item> {
        val found =
            ids
                .chunked(IN_CHUNK)
                .flatMap { db.browseQueries.shownWithIds(it).executeAsList() }
                .associateBy { it.id }
        return ids.mapNotNull { found[it] }
    }

    /** Places to pick, most photos first, counted and labelled as their search chips are. */
    suspend fun places(): List<PlaceCount> =
        withContext(Dispatchers.IO) {
            searchIndex.places()
        }

    suspend fun cameras(): List<CameraCount> =
        withContext(
            Dispatchers.IO,
        ) {
            db.browseQueries
                .cameras()
                .executeAsList()
                .map { CameraCount(it.camera, it.count) }
        }

    suspend fun details(assetId: String): ItemDetails? =
        withContext(Dispatchers.IO) {
            db.browseQueries.details(assetId).executeAsOneOrNull()?.let { row ->
                ItemDetails(
                    item =
                        TimelineItem(
                            id = row.id,
                            isVideo = row.kind == MediaKind.Video,
                            localDateTime = wallClock(row.local_date_time),
                            name = row.name,
                            durationMs = row.duration_ms,
                            width = row.width,
                            height = row.height,
                            orientation = row.orientation,
                            isMotionPhoto = row.motion_video_length != null,
                            isLivePhoto = row.live_video,
                            thumbnailPath = null,
                            isFavorite = row.favorite,
                            markable = row.fingerprint != null,
                        ),
                    isArchived = row.archived,
                    isHidden = row.hidden,
                    city = row.city,
                    region = row.region,
                    country = row.country,
                    folderPath = row.parent_path,
                    sizeBytes = row.size,
                    fileModifiedAt = Instant.ofEpochMilli(row.modified_at),
                    utcOffsetMinutes = row.utc_offset_minutes,
                    dateSource = row.date_source,
                    make = row.make,
                    model = row.model,
                    lens = row.lens,
                    iso = row.iso,
                    fNumber = row.f_number,
                    exposureTime = row.exposure_time,
                    focalLength = row.focal_length,
                    latitude = row.latitude,
                    longitude = row.longitude,
                    rating = row.rating,
                    description = row.description,
                    burstId = row.burst_id,
                    mimeType = row.mime_type,
                    unreadable = row.error?.let(UnreadableCause::of),
                )
            }
        }

    private fun Browse_item.toItem() =
        item(
            id,
            kind,
            local_date_time,
            name,
            duration_ms,
            width,
            height,
            orientation,
            motion_video_length,
            live_video,
            content_key,
            thumb_tier,
            thumb_version,
            favorite,
            fingerprint,
        )

    private fun AlbumCovers.toItem() =
        item(
            id,
            kind,
            local_date_time,
            name,
            duration_ms,
            width,
            height,
            orientation,
            motion_video_length,
            live_video,
            content_key,
            thumb_tier,
            thumb_version,
            favorite,
            fingerprint,
        )

    private fun item(
        id: String,
        kind: MediaKind,
        localDateTime: Long,
        name: String,
        durationMs: Long?,
        width: Long?,
        height: Long?,
        orientation: Long?,
        motionVideoLength: Long?,
        liveVideo: Boolean,
        contentKey: String,
        thumbTier: String?,
        thumbVersion: Long?,
        favorite: Boolean,
        fingerprint: String?,
    ) = TimelineItem(
        id = id,
        isVideo = kind == MediaKind.Video,
        localDateTime = wallClock(localDateTime),
        name = name,
        durationMs = durationMs,
        width = width,
        height = height,
        orientation = orientation,
        isMotionPhoto = motionVideoLength != null,
        isLivePhoto = liveVideo,
        thumbnailPath = thumbTier?.let { files.thumbnail(contentKey, it, thumbVersion!!).path },
        isFavorite = favorite,
        markable = fingerprint != null,
    )

    private fun wallClock(millis: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC)
}

/** [signature] moves when anything the day's tiles show changes; a collision is about one in a million. */
data class DayBucket(val day: LocalDate, val count: Long, val signature: Long)

data class SelectionSummary(
    val items: Long,
    val videos: Long,
    val bytes: Long,
    val favorites: Long,
    val first: LocalDate?,
    val last: LocalDate?,
)

private fun turned(orientation: Long?): Boolean = (orientation ?: 1) in 5..8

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
) {
    val turned: Boolean get() = turned(orientation)

    val shownWidth: Long? get() = if (turned) height else width

    val shownHeight: Long? get() = if (turned) width else height
}

data class AlbumSummary(val id: String, val name: String, val count: Long, val cover: TimelineItem?)

/** The box is in thousandths of the upright photo's width and height. */
data class ItemFace(val itemId: String, val key: String, val x0: Long, val y0: Long, val x1: Long, val y1: Long)

/** [shortName]: as [shortNames] shows [name] among the visible named people; a hidden person's is its name. */
data class PersonSummary(
    val id: String,
    val name: String?,
    val shortName: String?,
    val hidden: Boolean,
    val cover: ItemFace,
    val photos: Int,
)

data class PeopleShown(val people: List<PersonSummary>, val moves: Map<String, String>, val changes: Long)

data class FaceInItem(
    val face: ItemFace,
    val personId: String?,
    val name: String?,
    val personHidden: Boolean,
    val atBack: Boolean,
)

data class ItemDetails(
    val item: TimelineItem,
    val folderPath: String,
    val sizeBytes: Long,
    val fileModifiedAt: Instant,
    val utcOffsetMinutes: Long?,
    /** Which rule set the date, e.g. `SubSecDateTimeOriginal`; `FileModified` when no date was found. */
    val dateSource: String?,
    val make: String?,
    val model: String?,
    val lens: String?,
    val iso: Long?,
    val fNumber: Double?,
    val exposureTime: String?,
    val focalLength: Double?,
    val latitude: Double?,
    val longitude: Double?,
    val rating: Long?,
    val description: String?,
    val burstId: String?,
    val mimeType: String?,
    /** The reader's own reason is technical, so it is shown only among problem files. */
    val unreadable: UnreadableCause?,
    val isArchived: Boolean,
    val isHidden: Boolean,
    val city: String?,
    val region: String?,
    val country: String?,
) {
    val camera: String? get() = listOfNotNull(make, model).joinToString(" ").trim().ifEmpty { null }

    val dateFromFile: Boolean get() = dateSource == "FileModified"
}

sealed interface ItemQuery {
    sealed interface Scope : ItemQuery

    data object Timeline : Scope

    data class Folder(val sourceId: Long, val path: String) : Scope

    data object Favorites : Scope

    data object Archived : Scope

    /** The app shows these only after the device credential. */
    data object Hidden : Scope

    data class Album(val id: String) : Scope

    /** An ID that was merged or named resolves to where it moved. */
    data class Person(val id: String) : Scope

    /** The photos [chosen] keep, by date: the clauses' photos, without a search's tiers. */
    data class Search(val chosen: List<Clause>) : ItemQuery
}

private fun Days.toBucket() = DayBucket(LocalDate.parse(day!!), count, signature)
