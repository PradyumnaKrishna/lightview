// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.catalog.db.Browse_item
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.source.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneOffset

/**
 * Browsing queries over present files. Times are wall-clock capture times (see
 * `MediaRules`), so a photo taken at 23:30 in Paris is in that evening's day and
 * month wherever the phone is now. Live Photo videos are folded into their stills.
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
                        ),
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
        TimelineItem(
            id = id,
            isVideo = MediaKind.fromDb(kind) == MediaKind.Video,
            localDateTime = wallClock(local_date_time),
            name = name,
            durationMs = duration_ms,
            width = width,
            height = height,
            orientation = orientation,
            isMotionPhoto = motion_video_length != null,
            isLivePhoto = live_photo_id != null,
            thumbnailPath = thumb_tier?.let { files.thumbnail(content_key, it, thumb_version!!).path },
            thumbHash = thumbhash,
        )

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
)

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
)
