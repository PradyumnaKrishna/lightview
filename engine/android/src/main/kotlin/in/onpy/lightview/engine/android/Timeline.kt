// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.catalog.db.Browse_item
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.Search_item
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.source.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneOffset

/**
 * Browsing queries over present files. Times are wall-clock capture times (see
 * `MediaRules`), so a photo taken at 23:30 in Paris is in that evening's day and
 * month wherever the phone is now. Live Photo videos are folded into their stills.
 *
 * The user's marks decide where items show: archived items leave the timeline but
 * stay in folders, albums and search; hidden items appear only in [hidden].
 *
 * @param sourceId restricts results to one library folder; null means all.
 */
class Timeline internal constructor(private val db: CatalogDatabase, private val files: PreviewFiles) {
    /** Months that contain media, newest first. */
    suspend fun months(sourceId: Long? = null): List<MonthBucket> =
        withContext(Dispatchers.IO) {
            db.browseQueries.months(sourceId).executeAsList().map {
                MonthBucket(YearMonth.of(it.year!!.toInt(), it.month!!.toInt()), it.count)
            }
        }

    /** Items captured in [month], newest first. */
    suspend fun month(month: YearMonth, sourceId: Long? = null): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            val from =
                month
                    .atDay(1)
                    .atStartOfDay()
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli()
            val to =
                month
                    .plusMonths(1)
                    .atDay(1)
                    .atStartOfDay()
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli()
            db.browseQueries
                .inRange(from, to, sourceId)
                .executeAsList()
                .map { it.toItem() }
        }

    /** Folders that contain media, as paths relative to each library folder. */
    suspend fun folders(): List<FolderEntry> =
        withContext(Dispatchers.IO) {
            db.browseQueries.folders().executeAsList().map {
                FolderEntry(
                    it.source_id,
                    it.parent_path,
                    it.count,
                )
            }
        }

    /** Items directly inside one folder, newest first. */
    suspend fun inFolder(sourceId: Long, path: String): List<TimelineItem> =
        withContext(
            Dispatchers.IO,
        ) {
            db.browseQueries
                .inFolder(sourceId, path)
                .executeAsList()
                .map { it.toItem() }
        }

    /** Favorites, newest first. */
    suspend fun favorites(): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            db.browseQueries
                .favorites()
                .executeAsList()
                .map { it.toItem() }
        }

    /** Archived items, newest first. */
    suspend fun archived(): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            db.browseQueries
                .archived()
                .executeAsList()
                .map { it.toItem() }
        }

    /** Hidden items, newest first; the app shows them only after the device credential. */
    suspend fun hidden(): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            db.browseQueries
                .hidden()
                .executeAsList()
                .map { it.toItem() }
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

    /** The album's present, non-hidden items, newest first. */
    suspend fun inAlbum(albumId: String): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            db.browseQueries
                .inAlbum(albumId)
                .executeAsList()
                .map { it.toItem() }
        }

    /**
     * Items matching [query], newest first, at most [limit]. Every word must appear in
     * the item's name, folder, camera, lens, description, place or album names
     * (case-insensitive, anywhere in a word); every filter given must hold. Hidden
     * items never match.
     */
    suspend fun search(query: SearchQuery, limit: Int = 500): List<TimelineItem> =
        withContext(Dispatchers.IO) {
            val words = query.words
            val first = words.firstOrNull()?.let { "%${escapeLike(it)}%" } ?: "%"
            db.browseQueries
                .search(
                    word = first,
                    fromMillis =
                        query.from
                            ?.atStartOfDay()
                            ?.toInstant(ZoneOffset.UTC)
                            ?.toEpochMilli(),
                    toMillis =
                        query.to
                            ?.plusDays(1)
                            ?.atStartOfDay()
                            ?.toInstant(ZoneOffset.UTC)
                            ?.toEpochMilli(),
                    kind = query.kind?.dbValue,
                    camera = query.camera,
                    city = query.place?.city,
                    region = query.place?.region,
                    country = query.place?.country,
                    // The first word narrows in SQL; later words are checked here.
                    limit = if (words.size > 1) Long.MAX_VALUE else limit.toLong(),
                ).executeAsList()
                .asSequence()
                .filter { row -> words.drop(1).all { it in row.search_text } }
                .take(limit)
                .map { it.toItem() }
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
    suspend fun cameras(): List<String> = withContext(Dispatchers.IO) { db.browseQueries.cameras().executeAsList() }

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
                            isLivePhoto = row.live_photo_id != null,
                            thumbnailPath = null,
                            thumbHash = null,
                            isFavorite = row.favorite,
                            markable = row.fingerprint != null,
                        ),
                    isArchived = row.archived,
                    isHidden = row.hidden,
                    place = listOfNotNull(row.city, row.region, row.country).joinToString(", ").ifEmpty { null },
                    folderPath = row.parent_path,
                    sizeBytes = row.size,
                    fileModifiedAt = Instant.ofEpochMilli(row.modified_at),
                    capturedAt = row.date_time_original?.let(Instant::ofEpochMilli),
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
                    unreadableReason = row.error,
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
            live_photo_id,
        ) {
            copy(
                thumbnailPath = thumb_tier?.let { files.thumbnail(content_key, it, thumb_version!!).path },
                thumbHash = thumbhash,
                isFavorite = favorite,
                markable = fingerprint != null,
            )
        }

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
            live_photo_id,
        ) {
            copy(
                thumbnailPath = thumb_tier?.let { files.thumbnail(content_key, it, thumb_version!!).path },
                thumbHash = thumbhash,
                isFavorite = favorite,
                markable = fingerprint != null,
            )
        }

    /** The fields every browsing row shares; [rest] fills in what its row type adds. */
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
        livePhotoId: String?,
        rest: TimelineItem.() -> TimelineItem,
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
        isLivePhoto = livePhotoId != null,
        thumbnailPath = null,
        thumbHash = null,
        isFavorite = false,
        markable = false,
    ).rest()

    /** Makes [word] match itself literally in a LIKE pattern escaped with `\`. */
    private fun escapeLike(word: String) = word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun wallClock(millis: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC)
}

data class MonthBucket(val month: YearMonth, val count: Long)

data class FolderEntry(val sourceId: Long, val path: String, val count: Long)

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
    /** ~25-byte placeholder to paint before [thumbnailPath] loads. */
    val thumbHash: ByteArray?,
    val isFavorite: Boolean,
    /** The item can be marked or added to albums: its metadata, and so its fingerprint, is read. */
    val markable: Boolean,
)

data class AlbumSummary(val id: String, val name: String, val count: Long, val cover: TimelineItem?)

/** A town and how many visible items were taken there. */
data class PlaceCount(val city: String, val region: String?, val country: String?, val count: Long)

/** A place to search in, as [Timeline.places] lists it. */
data class PlaceFilter(val city: String, val region: String?, val country: String?)

/**
 * A search: free text plus optional filters, all of which must hold. Built from what
 * the app sends; [text] is split into lower-case words.
 */
data class SearchQuery(
    val text: String,
    val from: LocalDate? = null,
    /** Inclusive. */
    val to: LocalDate? = null,
    val kind: MediaKind? = null,
    /** As [Timeline.cameras] lists it. */
    val camera: String? = null,
    val place: PlaceFilter? = null,
) {
    val words: List<String> get() = text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
}

data class ItemDetails(
    val item: TimelineItem,
    val folderPath: String,
    val sizeBytes: Long,
    val fileModifiedAt: Instant,
    val capturedAt: Instant?,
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
    /** Why the file could not be parsed, if it could not. */
    val unreadableReason: String?,
    val isArchived: Boolean,
    val isHidden: Boolean,
    /** Where it was taken, named offline from its position: "Panaji, Goa, India". */
    val place: String?,
)
