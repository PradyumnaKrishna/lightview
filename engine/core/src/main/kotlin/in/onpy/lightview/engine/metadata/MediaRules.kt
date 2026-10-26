// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import `in`.onpy.lightview.engine.source.MediaKind
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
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
 * Immich's metadata rules (server `metadata.service.ts`, v3.3.5), ported to run on
 * [RawTags] from metadata-extractor instead of ExifTool. Pure and deterministic:
 * the same tags always produce the same result.
 *
 * Offsets are decided in exiftool-vendored's order, which Immich uses: the date's own or an EXIF
 * offset tag; the zone at the GPS position (right on that date, daylight saving included); the
 * gap between the GPS clock and the camera's; else none.
 *
 * Deliberate differences from Immich:
 * - With no capture date, the file's modified time is shown as wall clock in
 *   [deviceZone]; Immich shows it in UTC.
 * - Time zones are stored as UTC offsets. Inferring a zone from GPS position needs
 *   time-zone boundary data and is not done yet; such files keep their wall clock.
 */
object MediaRules {
    const val RULES_VERSION = 1L

    fun derive(tags: RawTags, kind: MediaKind, fileModifiedAt: Instant, deviceZone: ZoneId): MediaMetadata {
        val orientation = orientation(tags, kind)
        val date = captureDate(tags)
        val (local, instant, offset, source) =
            if (date != null) {
                val offset = date.offset ?: backfilledOffset(tags) ?: offsetFromGpsTime(tags, date.local)
                val instant = date.local.toInstant(offset ?: ZoneOffset.UTC)
                Resolved(date.local, instant, offset?.totalSeconds?.div(60), date.source)
            } else {
                Resolved(LocalDateTime.ofInstant(fileModifiedAt, deviceZone), fileModifiedAt, null, "FileModified")
            }
        val (latitude, longitude) = gps(tags)
        return MediaMetadata(
            localDateTime = local,
            dateTimeOriginal = instant,
            utcOffsetMinutes = offset,
            dateSource = source,
            width = dimension(tags, kind, "Width"),
            height = dimension(tags, kind, "Height"),
            orientation = orientation,
            durationMs = if (kind == MediaKind.Video) duration(tags) else null,
            make = tags.first("Exif IFD0/Make", "QuickTime Metadata/Make")?.trim(),
            model = tags.first("Exif IFD0/Model", "QuickTime Metadata/Model")?.trim(),
            lens = tags["Exif SubIFD/Lens Model"]?.trim(),
            iso =
                tags
                    .first("Exif SubIFD/Recommended Exposure Index", "Exif SubIFD/ISO Speed Ratings")
                    ?.substringBefore(' ')
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 },
            fNumber = tags["Exif SubIFD/F-Number"]?.let(::rational)?.takeIf { it > 0 },
            exposureTime = tags["Exif SubIFD/Exposure Time"],
            focalLength = tags["Exif SubIFD/Focal Length"]?.let(::rational)?.takeIf { it > 0 },
            latitude = latitude,
            longitude = longitude,
            rating =
                tags
                    .first("XMP/xmp:Rating", "Exif IFD0/Rating")
                    ?.toDoubleOrNull()
                    ?.toInt()
                    ?.takeIf { it in 1..5 },
            description =
                tags
                    .first("Exif IFD0/Image Description", "XMP/dc:description[1]")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
            livePhotoId = tags.firstEndingWith("/Content Identifier", "/Media Group UUID"),
            burstId =
                tags.first("XMP/GCamera:BurstID", "Apple Makernote/Burst UUID", "XMP/MicrosoftPhoto:CameraBurstID")
                    ?: tags.firstEndingWith("/Media Unique ID"),
            motionVideoLength = motionVideoLength(tags),
            mimeType = tags["File Type/Detected MIME Type"],
        )
    }

    private data class Resolved(
        val local: LocalDateTime,
        val instant: Instant,
        val offsetMinutes: Int?,
        val source: String,
    )

    private class Candidate(val local: LocalDateTime, val offset: ZoneOffset?, val source: String)

    /**
     * Immich's `EXIF_DATE_TAGS` priority, with each ExifTool tag mapped to the
     * metadata-extractor tags that carry it.
     */
    private fun captureDate(tags: RawTags): Candidate? =
        sequence {
            yield(exifDate(tags, "Original", "SubSecDateTimeOriginal"))
            yield(exifDate(tags, "Digitized", "SubSecCreateDate"))
            yield(isoDate(tags["XMP/exif:DateTimeOriginal"], "DateTimeOriginal"))
            yield(isoDate(tags["QuickTime Metadata/Creation Date"], "CreationDate"))
            yield(isoDate(tags["XMP/xmp:CreateDate"], "CreateDate"))
            yield(videoUtcDate(tags.first("QuickTime/Creation Time", "MP4/Creation Time"), "CreateDate"))
            yield(
                videoUtcDate(tags.first("QuickTime Video/Creation Time", "MP4 Video/Creation Time"), "MediaCreateDate"),
            )
            yield(isoDate(tags["XMP/photoshop:DateCreated"], "DateTimeCreated"))
            yield(iptcDate(tags))
            yield(gpsDate(tags)?.let { Candidate(it, ZoneOffset.UTC, "GPSDateTime") })
        }.firstOrNull { it != null }

    /** EXIF date plus its sub-seconds and offset tags, as ExifTool's SubSec composites. */
    private fun exifDate(tags: RawTags, which: String, source: String): Candidate? {
        val local = exifLocal(tags["Exif SubIFD/Date/Time $which"]) ?: return null
        val subSec = tags["Exif SubIFD/Sub-Sec Time $which"]?.filter(Char::isDigit)?.take(9)
        val withSubSec = if (subSec.isNullOrEmpty()) local else local.withNano(subSec.padEnd(9, '0').toInt())
        return Candidate(withSubSec, offset(tags["Exif SubIFD/Time Zone $which"]), source)
    }

    private fun exifLocal(text: String?): LocalDateTime? {
        val match = EXIF_DATE.matchEntire(text?.trim() ?: return null) ?: return null
        val (y, mo, d, h, mi, s) = match.destructured
        return runCatching { LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt()) }
            .getOrNull()
            ?.takeIf(::plausible)
    }

    /** ISO 8601 with optional offset, as XMP and QuickTime metadata write dates. */
    private fun isoDate(text: String?, source: String): Candidate? {
        val value = text?.trim()?.replace(Regex("([+-]\\d{2})(\\d{2})$"), "$1:$2") ?: return null
        return try {
            val parsed = OffsetDateTime.parse(value)
            Candidate(parsed.toLocalDateTime(), parsed.offset, source)
        } catch (_: DateTimeParseException) {
            runCatching { LocalDateTime.parse(value) }
                .recoverCatching { LocalDate.parse(value).atStartOfDay() }
                .getOrNull()
                ?.let { Candidate(it, null, source) }
        }?.takeIf { plausible(it.local) }
    }

    /** QuickTime header dates are UTC (Immich reads them with `defaultVideosToUTC`). */
    private fun videoUtcDate(text: String?, source: String): Candidate? {
        val instant = runCatching { Instant.parse(text ?: return null) }.getOrNull() ?: return null
        if (instant == QUICKTIME_EPOCH) return null
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC).takeIf(::plausible)?.let {
            Candidate(it, ZoneOffset.UTC, source)
        }
    }

    private fun iptcDate(tags: RawTags): Candidate? {
        val date = tags["IPTC/Date Created"]?.filter(Char::isDigit)?.takeIf { it.length == 8 } ?: return null
        val local =
            runCatching { LocalDate.parse("${date.take(4)}-${date.substring(4, 6)}-${date.takeLast(2)}") }.getOrNull()
                ?: return null
        val time = tags["IPTC/Time Created"]?.trim()
        val match = time?.let { IPTC_TIME.matchEntire(it) }
        return if (match == null) {
            Candidate(local.atStartOfDay(), null, "DateTimeCreated")
        } else {
            val (h, mi, s, off) = match.destructured
            Candidate(local.atTime(h.toInt(), mi.toInt(), s.toInt()), offset(off), "DateTimeCreated")
        }
    }

    private fun gpsDate(tags: RawTags): LocalDateTime? {
        val date = tags["GPS/GPS Date Stamp"]?.trim()?.replace(':', '-') ?: return null
        val parts = tags["GPS/GPS Time-Stamp"]?.split(' ')?.map(::rational) ?: return null
        if (parts.size != 3 || parts.any { it == null }) return null
        val seconds = parts[0]!! * 3600 + parts[1]!! * 60 + parts[2]!!
        val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return null
        return day.atStartOfDay().plusNanos((seconds * 1e9).toLong()).takeIf(::plausible)
    }

    /** Another offset tag in the file applies to an offset-less date (exiftool-vendored `backfillTimezones`). */
    private fun backfilledOffset(tags: RawTags): ZoneOffset? =
        offset(tags.first("Exif SubIFD/Time Zone Original", "Exif SubIFD/Time Zone Digitized", "Exif SubIFD/Time Zone"))

    /**
     * Offset implied by the GPS clock (UTC) against the camera's wall clock, rounded
     * to 15 minutes (exiftool-vendored `inferTimezoneFromDatestamps`). Only trusted
     * when the two are within 14 hours, i.e. plausibly the same moment.
     */
    private fun offsetFromGpsTime(tags: RawTags, local: LocalDateTime): ZoneOffset? {
        val utc = gpsDate(tags) ?: return null
        val minutes =
            java.time.Duration
                .between(utc, local)
                .toMinutes()
        val rounded = (minutes / 15.0).roundToInt() * 15
        return if (abs(rounded) <= 14 * 60) ZoneOffset.ofTotalSeconds(rounded * 60) else null
    }

    private fun offset(text: String?): ZoneOffset? {
        val value = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value == "Z") return ZoneOffset.UTC
        return runCatching { ZoneOffset.of(value) }.getOrNull()
    }

    private fun plausible(local: LocalDateTime) = local.year in 1850..2200

    private fun dimension(tags: RawTags, kind: MediaKind, axis: String): Int? {
        val keys =
            when (kind) {
                MediaKind.Video -> {
                    listOf("MP4 Video/$axis", "QuickTime Video/$axis", "ISOBMFF/Track $axis")
                }

                // For HEIF, the primary item's size: EXIF sizes can be stale and the
                // HEIF directory reports the first grid tile.
                MediaKind.Image -> {
                    listOf(
                        "JPEG/Image $axis",
                        "ISOBMFF/Primary $axis",
                        "Exif SubIFD/Exif Image $axis",
                        "HEIF/$axis",
                        "PNG-IHDR/Image $axis",
                        "GIF Header/Image $axis",
                        "WebP/Image $axis",
                    )
                }
            }
        return keys.firstNotNullOfOrNull { tags[it]?.toDoubleOrNull()?.toInt() }?.takeIf { it > 0 }
    }

    private fun orientation(tags: RawTags, kind: MediaKind): Int? {
        if (kind == MediaKind.Video) {
            val degrees =
                tags.first("MP4/Rotation", "QuickTime/Rotation")?.toDoubleOrNull()?.roundToInt() ?: return null
            return when (((degrees % 360) + 360) % 360) {
                0 -> 1
                90 -> 8
                180 -> 3
                270 -> 6
                else -> null
            }
        }
        // HEIF orientation comes from the irot box; Immich ignores the EXIF tag there.
        tags["HEIF/Rotation"]?.toIntOrNull()?.let { irot ->
            return when (if (irot > 3) irot / 90 % 4 else irot) {
                0 -> 1
                1 -> 8
                2 -> 3
                3 -> 6
                else -> null
            }
        }
        return tags["Exif IFD0/Orientation"]?.toIntOrNull()?.takeIf { it in 1..8 }
    }

    private fun duration(tags: RawTags): Long? =
        tags
            .first("MP4/Duration in Seconds", "QuickTime/Duration in Seconds")
            ?.let(::rational)
            ?.takeIf { it > 0 }
            ?.let { (it * 1000).roundToInt().toLong() }

    private fun gps(tags: RawTags): Pair<Double?, Double?> {
        val fromExif =
            dms(tags["GPS/GPS Latitude"], tags["GPS/GPS Latitude Ref"], "S")?.let { lat ->
                dms(tags["GPS/GPS Longitude"], tags["GPS/GPS Longitude Ref"], "W")?.let { lat to it }
            }
        val position = fromExif ?: iso6709(tags.firstEndingWith("/ISO 6709"))
        // Immich treats 0,0 as "no location"; cameras write it when they have no fix.
        return if (position == null || (position.first == 0.0 && position.second == 0.0)) null to null else position
    }

    private fun dms(text: String?, ref: String?, negative: String): Double? {
        val parts = text?.split(' ')?.map(::rational) ?: return null
        if (parts.isEmpty() || parts.any { it == null }) return null
        val value = parts[0]!! + (parts.getOrNull(1) ?: 0.0) / 60 + (parts.getOrNull(2) ?: 0.0) / 3600
        return if (ref?.trim()?.uppercase() == negative) -value else value
    }

    private fun iso6709(text: String?): Pair<Double, Double>? {
        val match = ISO_6709.find(text ?: return null) ?: return null
        return match.groupValues[1].toDouble() to match.groupValues[2].toDouble()
    }

    private fun motionVideoLength(tags: RawTags): Long? {
        val isMotion = tags["XMP/GCamera:MotionPhoto"] == "1" || tags["XMP/GCamera:MicroVideo"] == "1"
        if (!isMotion) return null
        tags["XMP/GCamera:MicroVideoOffset"]?.toLongOrNull()?.let { return it }
        val item =
            tags.values.entries.firstOrNull { (key, value) ->
                key.startsWith("XMP/Container:Directory[") && key.endsWith("/Item:Semantic") && value == "MotionPhoto"
            } ?: return null
        val prefix = item.key.removeSuffix("/Item:Semantic")
        return tags["$prefix/Item:Length"]?.toLongOrNull()?.takeIf { it > 0 }
    }

    private fun rational(text: String): Double? {
        val parts = text.trim().split('/')
        val numerator = parts[0].toDoubleOrNull() ?: return null
        if (parts.size == 1) return numerator
        val denominator = parts[1].toDoubleOrNull()?.takeIf { it != 0.0 } ?: return null
        return numerator / denominator
    }

    private fun RawTags.firstEndingWith(vararg suffixes: String): String? =
        suffixes.firstNotNullOfOrNull { suffix -> values.entries.firstOrNull { it.key.endsWith(suffix) }?.value }

    private val EXIF_DATE = Regex("(\\d{4})[:-](\\d{2})[:-](\\d{2})[ T](\\d{2}):(\\d{2}):(\\d{2}).*")
    private val IPTC_TIME = Regex("(\\d{2}):?(\\d{2}):?(\\d{2})([+-]\\d{2}:?\\d{2})?")
    private val ISO_6709 = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)")
    private val QUICKTIME_EPOCH = Instant.parse("1904-01-01T00:00:00Z")
}
