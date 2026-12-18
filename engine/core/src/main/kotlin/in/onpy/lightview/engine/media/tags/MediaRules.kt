// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import `in`.onpy.lightview.engine.source.MediaKind
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class MediaMetadata(
    val localDateTime: LocalDateTime,
    /** Equals [localDateTime] read as UTC when [utcOffsetMinutes] is unknown. */
    val dateTimeOriginal: Instant,
    val utcOffsetMinutes: Int?,
    /** `FileModified` when no capture date was found. */
    val dateSource: String,
    val width: Int?,
    val height: Int?,
    val orientation: Int?,
    val durationMs: Long?,
    val make: String?,
    val model: String?,
    val lens: String?,
    val iso: Int?,
    val fNumber: Double?,
    val exposureTime: String?,
    val focalLength: Double?,
    val latitude: Double?,
    val longitude: Double?,
    val rating: Int?,
    val description: String?,
    val livePhotoId: String?,
    val burstId: String?,
    /** Null for files that are not motion photos. */
    val motionVideoLength: Long?,
    val mimeType: String?,
)

/**
 * Gives the same dates, sizes and places as Immich's server `metadata.service.ts` (v3.3.5).
 * Bump [RULES_VERSION] after any change to the output; catalogs re-derive from kept dumps.
 *
 * Offsets are decided in exiftool-vendored's order, which Immich uses: the date's own or an EXIF
 * offset tag; the zone at the GPS position (right on that date, daylight saving included); the
 * gap between the GPS clock and the camera's; else none.
 *
 * Deliberate differences from Immich: with no capture date, the file time is shown in [deviceZone],
 * not UTC; the zone at a position is the nearest town's, not from boundary polygons.
 */
object MediaRules {
    /** Bump it also when the place table is rebuilt: its zones decide offsets. */
    const val RULES_VERSION = 3L

    /** @param zoneAt the time zone at a position, or null when it is unknown. */
    fun derive(
        raw: RawTags,
        kind: MediaKind,
        fileModifiedAt: Instant,
        deviceZone: ZoneId,
        zoneAt: (GeoPoint) -> ZoneId?,
    ): MediaMetadata = derive(MediaTags.from(raw), kind, fileModifiedAt, deviceZone, zoneAt)

    fun derive(
        tags: MediaTags,
        kind: MediaKind,
        fileModifiedAt: Instant,
        deviceZone: ZoneId,
        zoneAt: (GeoPoint) -> ZoneId?,
    ): MediaMetadata {
        val size = if (kind == MediaKind.Video) tags.videoSize else imageSize(tags)
        // Immich treats 0,0 as "no location"; cameras write it when they have no fix.
        val position =
            (tags.exifPosition ?: tags.iso6709Position)?.takeUnless {
                it.latitude == 0.0 &&
                    it.longitude == 0.0
            }
        val date = captureDate(tags)?.let { inZone(it, tags, position?.let(zoneAt)) }
        return MediaMetadata(
            localDateTime = date?.local ?: LocalDateTime.ofInstant(fileModifiedAt, deviceZone),
            dateTimeOriginal = date?.local?.toInstant(date.offset ?: ZoneOffset.UTC) ?: fileModifiedAt,
            utcOffsetMinutes = date?.offset?.totalSeconds?.div(60),
            dateSource = date?.source ?: "FileModified",
            width = size?.width,
            height = size?.height,
            orientation = orientation(tags, kind),
            durationMs =
                tags.videoDuration?.takeIf { kind == MediaKind.Video }?.toDouble()?.takeIf { it > 0 }?.let {
                    (
                        it *
                            1000
                    ).roundToInt().toLong()
                },
            make = tags.make,
            model = tags.model,
            lens = tags.lens,
            iso = tags.iso?.takeIf { it > 0 },
            fNumber = tags.fNumber?.toDouble()?.takeIf { it > 0 },
            exposureTime = tags.exposureTime?.let(::exposureText),
            focalLength = tags.focalLength?.toDouble()?.takeIf { it > 0 },
            latitude = position?.latitude,
            longitude = position?.longitude,
            rating = tags.rating?.takeIf { it in 1..5 },
            description = tags.description,
            livePhotoId = tags.livePhotoId,
            burstId = tags.burstId,
            motionVideoLength = tags.motionVideoLength?.takeIf { tags.isMotionPhoto },
            mimeType = tags.mimeType,
        )
    }

    /** [utc] dates (video headers, the GPS clock) are instants written as UTC, not wall clocks. */
    private class CaptureDate(
        val local: LocalDateTime,
        val offset: ZoneOffset?,
        val source: String,
        val utc: Boolean = false,
    )

    private fun inZone(date: CaptureDate, tags: MediaTags, zone: ZoneId?): CaptureDate {
        if (date.utc) {
            if (zone == null) return date
            val instant = date.local.toInstant(ZoneOffset.UTC)
            val local = LocalDateTime.ofInstant(instant, zone)
            return CaptureDate(local, zone.rules.getOffset(instant), date.source)
        }
        val explicit = date.offset ?: tags.exifOffset
        if (explicit != null) return CaptureDate(date.local, explicit, date.source)
        val fromClock = offsetFromGpsClock(tags.gpsTime, date.local)
        // In the hour repeated when clocks go back, the GPS clock tells which one it was;
        // without it, the earlier (summer) offset is taken.
        val offset = zone?.let { ZonedDateTime.ofLocal(date.local, it, fromClock).offset } ?: fromClock
        return CaptureDate(date.local, offset, date.source)
    }

    /**
     * Immich's `EXIF_DATE_TAGS` priority: the first plausible date wins. Header dates
     * from videos are UTC (Immich reads them with `defaultVideosToUTC`).
     */
    private fun captureDate(tags: MediaTags): CaptureDate? {
        fun TagDateTime?.named(source: String) = this?.let { CaptureDate(it.local, it.offset, source) }

        fun Instant?.utc(source: String) =
            this?.let {
                CaptureDate(LocalDateTime.ofInstant(it, ZoneOffset.UTC), ZoneOffset.UTC, source, utc = true)
            }
        return listOfNotNull(
            tags.exifOriginal.named("SubSecDateTimeOriginal"),
            tags.exifDigitized.named("SubSecCreateDate"),
            tags.xmpDateTimeOriginal.named("DateTimeOriginal"),
            tags.quickTimeCreationDate.named("CreationDate"),
            tags.xmpCreateDate.named("CreateDate"),
            tags.movieCreated.utc("CreateDate"),
            tags.trackCreated.utc("MediaCreateDate"),
            tags.photoshopDateCreated.named("DateTimeCreated"),
            tags.iptcCreated.named("DateTimeCreated"),
            tags.gpsTime?.let { CaptureDate(it, ZoneOffset.UTC, "GPSDateTime", utc = true) },
        ).firstOrNull { it.local.year in 1850..2200 }
    }

    /** As exiftool-vendored's `inferTimezoneFromDatestamps`: beyond 14 hours the clocks are not the same moment. */
    private fun offsetFromGpsClock(gpsTime: LocalDateTime?, local: LocalDateTime): ZoneOffset? {
        val minutes = Duration.between(gpsTime ?: return null, local).toMinutes()
        val rounded = (minutes / 15.0).roundToInt() * 15
        return if (abs(rounded) <= 14 * 60) ZoneOffset.ofTotalSeconds(rounded * 60) else null
    }

    /** For HEIF, the primary item's size: EXIF sizes can be stale and the first item may be a grid tile. */
    private fun imageSize(tags: MediaTags) =
        tags.jpegSize ?: tags.heifPrimarySize ?: tags.exifSize ?: tags.heifFirstItemSize ?: tags.pngSize ?: tags.gifSize
            ?: tags.webpSize

    /** As cameras and ExifTool print it: "1/300" rather than the raw "10/3000", seconds above a quarter. */
    internal fun exposureText(time: Rational): String? {
        val seconds = time.toDouble()
        if (!(seconds > 0)) return null
        if (seconds <= 0.25) return "1/${(1 / seconds).roundToInt()}"
        return "%.1f".format(Locale.ROOT, seconds).removeSuffix(".0")
    }

    private fun orientation(tags: MediaTags, kind: MediaKind): Int? =
        when {
            kind == MediaKind.Video -> {
                when (((tags.videoRotation ?: return null) % 360 + 360) % 360) {
                    0 -> 1
                    90 -> 8
                    180 -> 3
                    270 -> 6
                    else -> null
                }
            }

            // HEIF orientation comes from irot; Immich ignores the EXIF tag there.
            tags.heifRotation != null -> {
                when (tags.heifRotation) {
                    0 -> 1
                    1 -> 8
                    2 -> 3
                    3 -> 6
                    else -> null
                }
            }

            else -> {
                tags.exifOrientation?.takeIf { it in 1..8 }
            }
        }
}
