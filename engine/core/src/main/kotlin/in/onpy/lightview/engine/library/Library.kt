// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import app.cash.sqldelight.coroutines.asFlow
import `in`.onpy.lightview.engine.catalog.db.Browse_item
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Days
import `in`.onpy.lightview.engine.catalog.db.Search_item
import `in`.onpy.lightview.engine.catalog.db.VisibleFaces
import `in`.onpy.lightview.engine.catalog.db.VisibleFacesOf
import `in`.onpy.lightview.engine.metadata.UnreadableCause
import `in`.onpy.lightview.engine.ml.PersonMoves
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.preview.Previews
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
) {
    private companion object {
        /** Items per page: a few screens of tiles. */
        const val PAGE = 256L

        /** Keys per `IN` list, well under SQLite's variable limit. */
        const val CHUNK = 500
        private const val DAY_MILLIS = 86_400_000L

        /** Matches the face model's size bar: smaller faces never build a group People shows. */
        const val SMALL_FACE = 40
    }

    /** Days that contain media, newest first, with how many items each holds. */
    suspend fun days(query: ItemQuery = ItemQuery.Timeline): List<DayBucket> =
        withContext(Dispatchers.IO) {
            when (query) {
                is ItemQuery.Search -> {
                    search(query.query, 0, Long.MAX_VALUE)
                        .groupBy { wallClock(it.local_date_time).toLocalDate() }
                        .map { (day, rows) ->
                            // Moves when a tile does (a favourite, a new thumbnail), as the SQL days do.
                            val signature =
                                rows.fold(0L) { h, r ->
                                    h * 31 +
                                        (r.id + r.favorite + r.thumb_version + r.thumb_tier).hashCode()
                                }
                            DayBucket(day, rows.size.toLong(), signature)
                        }
                }

                is ItemQuery.Scope -> {
                    scoped(query) { (mark, folder, album, person) ->
                        db.browseQueries
                            .days(mark, folder?.first, folder?.second, album, person, null)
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
                .days("timeline", null, null, null, null, since)
                .executeAsList()
                .map(Days::toBucket)
        }

    /** Fetch on each emission: no change can fall between the fetch and the subscription. */
    fun changes(every: Duration = Duration.ofSeconds(1)): Flow<Unit> =
        flow {
            // Once when both queries are listening, then once per change of either: each
            // query's first emission is the library as it is, not a change, so a caller
            // opening a page loads it once.
            combine(
                db.browseQueries.days("timeline", null, null, null, null, null).asFlow(),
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

    /** [query]'s items captured on the days from [from] up to but not including [until], newest first. */
    suspend fun between(from: LocalDate, until: LocalDate, query: ItemQuery = ItemQuery.Timeline): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            when (query) {
                is ItemQuery.Search -> {
                    search(query.query, 0, Long.MAX_VALUE, window = from to until).map { it.toItem() }
                }

                is ItemQuery.Scope -> {
                    scoped(query) { (mark, folder, album, person) ->
                        db.browseQueries
                            .inRange(
                                mark,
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

    /** What the items [ids] hold, for the selection sheet. */
    suspend fun summary(ids: Collection<String>): SelectionSummary =
        withContext(Dispatchers.IO) {
            ids.chunked(500).map { db.browseQueries.summaryOf(it).executeAsOne() }.let { parts ->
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

    /** Years with visible items, newest first. */
    suspend fun years(): List<Int> =
        withContext(Dispatchers.IO) {
            db.browseQueries
                .years()
                .executeAsList()
                .mapNotNull { it?.toInt() }
        }

    /**
     * One page of [query]'s items, newest first: [limit] items from [offset]. Hidden items
     * appear only in [ItemQuery.Hidden]; archived ones leave the timeline but stay in
     * folders, albums and search.
     */
    suspend fun items(query: ItemQuery, offset: Long = 0, limit: Long = PAGE): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            when (query) {
                is ItemQuery.Search -> {
                    search(query.query, offset, limit).map { it.toItem() }
                }

                is ItemQuery.Scope -> {
                    scoped(query) { (mark, folder, album, person) ->
                        db.browseQueries
                            .scoped(mark, folder?.first, folder?.second, album, person, limit, offset)
                            .executeAsList()
                            .map { it.toItem() }
                    }
                }
            }
        }

    /** How many items [query] holds. */
    suspend fun count(query: ItemQuery): Long =
        withContext(Dispatchers.IO) {
            when (query) {
                is ItemQuery.Search -> {
                    search(query.query, 0, Long.MAX_VALUE).size.toLong()
                }

                is ItemQuery.Scope -> {
                    scoped(query) { (mark, folder, album, person) ->
                        db.browseQueries.scopedCount(mark, folder?.first, folder?.second, album, person).executeAsOne()
                    }
                }
            }
        }

    /** The scoped queries' parameters: a mark (none is ""), a folder, an album or a person. */
    private data class ScopeArgs(
        val mark: String,
        val folder: Pair<Long, String>? = null,
        val album: String? = null,
        val person: String? = null,
    )

    private fun <T> scoped(query: ItemQuery.Scope, read: (ScopeArgs) -> T): T =
        when (query) {
            ItemQuery.Timeline -> read(ScopeArgs("timeline"))
            is ItemQuery.Folder -> read(ScopeArgs("", folder = query.sourceId to query.path))
            ItemQuery.Favorites -> read(ScopeArgs("favorite"))
            ItemQuery.Archived -> read(ScopeArgs("archived"))
            ItemQuery.Hidden -> read(ScopeArgs("hidden"))
            is ItemQuery.Album -> read(ScopeArgs("", album = query.id))
            is ItemQuery.Person -> moves.read { moved, _ -> read(ScopeArgs("", person = moved[query.id] ?: query.id)) }
        }

    /** Albums, most recently changed first, each with its cover item. */
    suspend fun albums(): List<AlbumSummary> =
        withContext(Dispatchers.IO) {
            db.browseQueries.albums().executeAsList().map { album ->
                AlbumSummary(
                    id = album.id,
                    name = album.name,
                    count = album.count,
                    cover =
                        db.browseQueries
                            .albumCover(album.id)
                            .executeAsOneOrNull()
                            ?.toItem(),
                )
            }
        }

    /**
     * Everyone People shows (`ml/People`), hidden people included and marked: each with the
     * photos they are in, the faces waiting for "Same person?", and their cover face, the
     * user's choice while its photo is shown, else their clearest face. Named people come
     * first, then the rest, each by most photos. Hidden photos count for no one, and a person
     * left with no photo is left out.
     */
    suspend fun people(): List<PersonSummary> = withContext(Dispatchers.IO) { peopleNow() }

    private fun peopleNow(): List<PersonSummary> {
        val faces =
            db.peopleQueries
                .visibleFaces()
                .executeAsList()
                .groupBy { it.person_id!! }
        return db.peopleQueries
            .persons()
            .executeAsList()
            .mapNotNull { p ->
                val shown = faces[p.id].orEmpty()
                if (shown.isEmpty()) return@mapNotNull null
                val cover =
                    shown.firstOrNull { it.face_key == p.cover }
                        ?: shown.maxWith(compareBy<VisibleFaces>({ it.score }).thenByDescending { it.face_key })
                PersonSummary(
                    id = p.id,
                    name = p.name,
                    hidden = p.hidden != 0L,
                    cover = ItemFace(cover.item_id!!, cover.face_key, cover.x0, cover.y0, cover.x1, cover.y1),
                    photos = shown.distinctBy { it.fingerprint }.size,
                )
            }.sortedWith(compareBy({ it.name == null }, { -it.photos }, { it.name.orEmpty() }, { it.id }))
    }

    /** [personId]'s faces, clearest first, for choosing a cover; photos hidden left out. */
    suspend fun personFaces(personId: String): List<ItemFace> =
        withContext(Dispatchers.IO) {
            db.peopleQueries
                .visibleFacesOf(moves.resolve(personId))
                .executeAsList()
                .sortedWith(compareByDescending<VisibleFacesOf> { it.score }.thenBy { it.face_key })
                .map { ItemFace(it.item_id!!, it.face_key, it.x0, it.y0, it.x1, it.y1) }
        }

    /** Faces [keys] that are in photos shown (not hidden, present), in the order given; others left out. */
    suspend fun facesWithKeys(keys: List<String>): List<ItemFace> =
        withContext(Dispatchers.IO) {
            val found =
                keys
                    .distinct()
                    .chunked(CHUNK)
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

    private fun search(
        query: SearchQuery,
        offset: Long,
        limit: Long,
        window: Pair<LocalDate, LocalDate>? = null,
    ): List<Search_item> {
        val words = query.words
        val first = words.firstOrNull()?.let { "%${escapeLike(it)}%" } ?: "%"
        // SQL matches the first word, so with one word or none it pages too; later words
        // are checked here, over every match.
        val paged = words.size <= 1
        val rows =
            db.browseQueries
                .search(
                    word = first,
                    fromMillis = listOfNotNull(query.from?.startMillis(), window?.first?.startMillis()).maxOrNull(),
                    toMillis =
                        listOfNotNull(
                            query.to?.plusDays(1)?.startMillis(),
                            window?.second?.startMillis(),
                        ).minOrNull(),
                    anyType = query.types.isEmpty(),
                    photos = MediaType.Photo in query.types,
                    videos = MediaType.Video in query.types,
                    motionPhotos = MediaType.MotionPhoto in query.types,
                    livePhotos = MediaType.LivePhoto in query.types,
                    raw = MediaType.Raw in query.types,
                    rawExtensions = MediaKind.rawExtensions,
                    screenshots = MediaType.Screenshot in query.types,
                    panoramas = MediaType.Panorama in query.types,
                    camera = query.camera,
                    city = query.place?.city,
                    region = query.place?.region,
                    country = query.place?.country,
                    people = query.people,
                    peopleCount = query.people.size.toLong(),
                    limit = if (paged) limit else Long.MAX_VALUE,
                    offset = if (paged) offset else 0,
                ).executeAsList()
        if (paged) return rows
        return rows
            .asSequence()
            .filter { row -> words.drop(1).all { it in row.search_text } }
            .drop(offset.toInt())
            .take(limit.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .toList()
    }

    /** Places of visible items, most photographed first (at most 200), for the location filter. */
    suspend fun places(): List<PlaceCount> =
        withContext(Dispatchers.IO) {
            db.browseQueries
                .places()
                .executeAsList()
                .map { PlaceCount(it.city!!, it.region, it.country, it.count) }
        }

    /** Cameras that took visible items, for the search filter. */
    suspend fun cameras(): List<CameraCount> =
        withContext(
            Dispatchers.IO,
        ) {
            db.browseQueries
                .cameras()
                .executeAsList()
                .map { CameraCount(it.camera, it.count) }
        }

    /** Everything known about one item, or null if it is gone. */
    suspend fun details(assetId: String): ItemDetails? =
        withContext(Dispatchers.IO) {
            db.browseQueries.details(assetId).executeAsOneOrNull()?.let { row ->
                ItemDetails(
                    item =
                        TimelineItem(
                            id = row.id,
                            isVideo = MediaKind.fromDb(row.kind) == MediaKind.Video,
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

    private fun Search_item.toItem() =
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

    /** One browsing row as an item; both row types carry these columns. */
    private fun item(
        id: String,
        kind: String,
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
        isVideo = MediaKind.fromDb(kind) == MediaKind.Video,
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

    /** Makes [word] match itself literally in a LIKE pattern escaped with `\`. */
    private fun escapeLike(word: String) = word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun wallClock(millis: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC)

    /** Stored times are wall-clock millis read as UTC. */
    private fun LocalDate.startMillis() = atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
}

/** [signature] moves when anything the day's tiles show changes; a collision is about one in a million. */
data class DayBucket(val day: LocalDate, val count: Long, val signature: Long)

/** What a selection holds: items, how many are videos, their bytes, and their first and last days. */
data class SelectionSummary(
    val items: Long,
    val videos: Long,
    val bytes: Long,
    /** How many are favorites: all of them, and the selection's Favorite unfavorites. */
    val favorites: Long,
    val first: LocalDate?,
    val last: LocalDate?,
)

private fun turned(orientation: Long?): Boolean = (orientation ?: 1) in 5..8

/** One tile in the timeline. Metadata fields are null until extraction has run. */
data class TimelineItem(
    val id: String,
    val isVideo: Boolean,
    val localDateTime: LocalDateTime,
    val name: String,
    val durationMs: Long?,
    val width: Long?,
    val height: Long?,
    /** EXIF orientation 1–8; 5–8 mean width and height display swapped. */
    val orientation: Long?,
    val isMotionPhoto: Boolean,
    val isLivePhoto: Boolean,
    /** The grid thumbnail file, once one exists. */
    val thumbnailPath: String?,
    val isFavorite: Boolean,
    val markable: Boolean,
) {
    val turned: Boolean get() = turned(orientation)

    /** Width as shown, after [orientation]; null until extraction has run. */
    val shownWidth: Long? get() = if (turned) height else width

    /** Height as shown, after [orientation]. */
    val shownHeight: Long? get() = if (turned) width else height
}

data class AlbumSummary(val id: String, val name: String, val count: Long, val cover: TimelineItem?)

/** The box is in thousandths of the upright photo's width and height. */
data class ItemFace(val itemId: String, val key: String, val x0: Long, val y0: Long, val x1: Long, val y1: Long)

data class PersonSummary(val id: String, val name: String?, val hidden: Boolean, val cover: ItemFace, val photos: Int)

data class PeopleShown(val people: List<PersonSummary>, val moves: Map<String, String>, val changes: Long)

data class FaceInItem(
    val face: ItemFace,
    val personId: String?,
    val name: String?,
    val personHidden: Boolean,
    val atBack: Boolean,
)

/** A town and how many visible items were taken there. */
data class PlaceCount(val city: String, val region: String?, val country: String?, val count: Long)

/** A camera as search names it ("Google Pixel 9a"), with how many visible items it took. */
data class CameraCount(val name: String, val count: Long)

/** Types overlap (a motion photo is also a photo), and each is decided from the catalog alone, with no download. */
enum class MediaType { Photo, Video, MotionPhoto, LivePhoto, Raw, Screenshot, Panorama }

data class PlaceFilter(val city: String, val region: String?, val country: String?)

data class SearchQuery(
    val text: String,
    val from: LocalDate? = null,
    /** Inclusive. */
    val to: LocalDate? = null,
    /** Empty matches every item. */
    val types: Set<MediaType> = emptySet(),
    /** As [Library.cameras] lists it. */
    val camera: String? = null,
    val place: PlaceFilter? = null,
    val people: Set<String> = emptySet(),
) {
    val words: List<String> get() = text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
}

/** Everything known about one item, for the viewer's details; read from the catalog, no download. */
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
    /** The camera as search names it ([Library.cameras]): "Google Pixel 9a"; null when neither is known. */
    val camera: String? get() = listOfNotNull(make, model).joinToString(" ").trim().ifEmpty { null }

    /** No date was found in the file, so its modification time stands in. */
    val dateFromFile: Boolean get() = dateSource == "FileModified"
}

sealed interface ItemQuery {
    /** A query answered by one SQL scope rather than a search. */
    sealed interface Scope : ItemQuery

    /** Every visible item, archived and hidden ones left out. */
    data object Timeline : Scope

    data class Folder(val sourceId: Long, val path: String) : Scope

    data object Favorites : Scope

    data object Archived : Scope

    /** The app shows these only after the device credential. */
    data object Hidden : Scope

    data class Album(val id: String) : Scope

    /** An ID that was merged or named resolves to where it moved. */
    data class Person(val id: String) : Scope

    data class Search(val query: SearchQuery) : ItemQuery
}

private fun Days.toBucket() = DayBucket(LocalDate.parse(day!!), count, signature)
