// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

data class TagDateTime(val local: LocalDateTime, val offset: ZoneOffset?)

data class Rational(val numerator: Long, val denominator: Long) {
    init {
        require(denominator != 0L)
    }

    fun toDouble() = numerator.toDouble() / denominator

    override fun toString() = "$numerator/$denominator"
}

data class GeoPoint(val latitude: Double, val longitude: Double)

data class PixelSize(val width: Int, val height: Int)

/**
 * The only place that copes with malformed tag text: anything that does not parse is null.
 * A change here changes rule output, so bump [MediaRules.RULES_VERSION].
 */
data class MediaTags(
    val exifOriginal: TagDateTime?,
    val exifDigitized: TagDateTime?,
    val xmpDateTimeOriginal: TagDateTime?,
    val quickTimeCreationDate: TagDateTime?,
    val xmpCreateDate: TagDateTime?,
    /** UTC. */
    val movieCreated: Instant?,
    val trackCreated: Instant?,
    val photoshopDateCreated: TagDateTime?,
    val iptcCreated: TagDateTime?,
    /** UTC wall clock. */
    val gpsTime: LocalDateTime?,
    val exifOffset: ZoneOffset?,
    val jpegSize: PixelSize?,
    val heifPrimarySize: PixelSize?,
    val exifSize: PixelSize?,
    val heifFirstItemSize: PixelSize?,
    val pngSize: PixelSize?,
    val gifSize: PixelSize?,
    val webpSize: PixelSize?,
    val videoSize: PixelSize?,
    val exifOrientation: Int?,
    /** HEIF `irot`, in quarter turns anticlockwise (0–3). */
    val heifRotation: Int?,
    val videoRotation: Int?,
    val videoDuration: Rational?,
    val make: String?,
    val model: String?,
    val lens: String?,
    val iso: Int?,
    val fNumber: Rational?,
    val exposureTime: Rational?,
    val focalLength: Rational?,
    val exifPosition: GeoPoint?,
    val iso6709Position: GeoPoint?,
    val rating: Int?,
    val description: String?,
    val livePhotoId: String?,
    val burstId: String?,
    val isMotionPhoto: Boolean,
    val motionVideoLength: Long?,
    val mimeType: String?,
) {
    companion object {
        fun from(raw: RawTags): MediaTags =
            with(Parser(raw)) {
                MediaTags(
                    exifOriginal = exifDate("Original"),
                    exifDigitized = exifDate("Digitized"),
                    xmpDateTimeOriginal = isoDate("XMP/exif:DateTimeOriginal"),
                    quickTimeCreationDate = isoDate("QuickTime Metadata/Creation Date"),
                    xmpCreateDate = isoDate("XMP/xmp:CreateDate"),
                    movieCreated = headerInstant("QuickTime/Creation Time", "MP4/Creation Time"),
                    trackCreated = headerInstant("QuickTime Video/Creation Time", "MP4 Video/Creation Time"),
                    photoshopDateCreated = isoDate("XMP/photoshop:DateCreated"),
                    iptcCreated = iptcDate(),
                    gpsTime = gpsTime(),
                    exifOffset =
                        offset(
                            raw.first(
                                "Exif SubIFD/Time Zone Original",
                                "Exif SubIFD/Time Zone Digitized",
                                "Exif SubIFD/Time Zone",
                            ),
                        ),
                    jpegSize = size("JPEG/Image Width", "JPEG/Image Height"),
                    heifPrimarySize = size("ISOBMFF/Primary Width", "ISOBMFF/Primary Height"),
                    exifSize = size("Exif SubIFD/Exif Image Width", "Exif SubIFD/Exif Image Height"),
                    heifFirstItemSize = size("HEIF/Width", "HEIF/Height"),
                    pngSize = size("PNG-IHDR/Image Width", "PNG-IHDR/Image Height"),
                    gifSize = size("GIF Header/Image Width", "GIF Header/Image Height"),
                    webpSize = size("WebP/Image Width", "WebP/Image Height"),
                    videoSize =
                        size("MP4 Video/Width", "MP4 Video/Height")
                            ?: size("QuickTime Video/Width", "QuickTime Video/Height")
                            ?: size("ISOBMFF/Track Width", "ISOBMFF/Track Height"),
                    exifOrientation = int("Exif IFD0/Orientation"),
                    heifRotation = int("HEIF/Rotation")?.let { if (it > 3) it / 90 % 4 else it },
                    videoRotation =
                        number(
                            raw.first("MP4/Rotation", "QuickTime/Rotation"),
                        )?.let { Math.round(it).toInt() },
                    videoDuration = rational(raw.first("MP4/Duration in Seconds", "QuickTime/Duration in Seconds")),
                    make = text(raw.first("Exif IFD0/Make", "QuickTime Metadata/Make")),
                    model = text(raw.first("Exif IFD0/Model", "QuickTime Metadata/Model")),
                    lens = text(raw["Exif SubIFD/Lens Model"]),
                    iso = int("Exif SubIFD/Recommended Exposure Index") ?: int("Exif SubIFD/ISO Speed Ratings"),
                    fNumber = rational(raw["Exif SubIFD/F-Number"]),
                    exposureTime = rational(raw["Exif SubIFD/Exposure Time"]),
                    focalLength = rational(raw["Exif SubIFD/Focal Length"]),
                    exifPosition = exifPosition(),
                    iso6709Position = iso6709(firstEndingWith("/ISO 6709")),
                    rating = number(raw.first("XMP/xmp:Rating", "Exif IFD0/Rating"))?.toInt(),
                    description = text(raw.first("Exif IFD0/Image Description", "XMP/dc:description[1]")),
                    livePhotoId = text(firstEndingWith("/Content Identifier", "/Media Group UUID")),
                    burstId =
                        text(
                            raw.first(
                                "XMP/GCamera:BurstID",
                                "Apple Makernote/Burst UUID",
                                "XMP/MicrosoftPhoto:CameraBurstID",
                            ),
                        )
                            ?: text(firstEndingWith("/Media Unique ID")),
                    isMotionPhoto = raw["XMP/GCamera:MotionPhoto"] == "1" || raw["XMP/GCamera:MicroVideo"] == "1",
                    motionVideoLength = motionVideoLength(),
                    mimeType = text(raw["File Type/Detected MIME Type"]),
                )
            }
    }
}

private class Parser(private val raw: RawTags) {
    fun text(value: String?) = value?.trim()?.takeIf { it.isNotEmpty() }

    fun number(value: String?) = value?.trim()?.substringBefore(' ')?.toDoubleOrNull()

    fun int(key: String) = number(raw[key])?.toInt()

    fun rational(value: String?): Rational? {
        val parts = value?.trim()?.split('/') ?: return null
        val numerator = parts[0].toLongOrNull() ?: return null
        val denominator = if (parts.size == 1) 1L else parts[1].toLongOrNull() ?: return null
        return if (denominator == 0L) null else Rational(numerator, denominator)
    }

    fun size(widthKey: String, heightKey: String): PixelSize? {
        val width = int(widthKey)?.takeIf { it > 0 } ?: return null
        val height = int(heightKey)?.takeIf { it > 0 } ?: return null
        return PixelSize(width, height)
    }

    fun offset(value: String?): ZoneOffset? {
        val text = text(value) ?: return null
        if (text == "Z") return ZoneOffset.UTC
        return try {
            ZoneOffset.of(text)
        } catch (_: java.time.DateTimeException) {
            null
        }
    }

    /** EXIF date plus its sub-seconds and offset tags, as ExifTool's SubSec composites. */
    fun exifDate(which: String): TagDateTime? {
        val match = EXIF_DATE.matchEntire(text(raw["Exif SubIFD/Date/Time $which"]) ?: return null) ?: return null
        val (y, mo, d, h, mi, s) = match.destructured
        val subSec = raw["Exif SubIFD/Sub-Sec Time $which"]?.filter(Char::isDigit)?.take(9)
        val nanos = if (subSec.isNullOrEmpty()) 0 else subSec.padEnd(9, '0').toInt()
        val local =
            dateTime { LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt(), nanos) }
        return local?.let { TagDateTime(it, offset(raw["Exif SubIFD/Time Zone $which"])) }
    }

    fun isoDate(key: String): TagDateTime? {
        val value = text(raw[key])?.replace(COMPACT_OFFSET, "$1:$2") ?: return null
        dateTime { OffsetDateTime.parse(value) }?.let { return TagDateTime(it.toLocalDateTime(), it.offset) }
        val local = dateTime { LocalDateTime.parse(value) } ?: dateTime { LocalDate.parse(value).atStartOfDay() }
        return local?.let { TagDateTime(it, null) }
    }

    fun headerInstant(vararg keys: String): Instant? =
        text(raw.first(*keys))
            ?.let { dateTime { Instant.parse(it) } }
            ?.takeIf { it != QUICKTIME_EPOCH }

    fun iptcDate(): TagDateTime? {
        val date = raw["IPTC/Date Created"]?.filter(Char::isDigit)?.takeIf { it.length == 8 } ?: return null
        val day =
            dateTime { LocalDate.of(date.take(4).toInt(), date.substring(4, 6).toInt(), date.takeLast(2).toInt()) }
                ?: return null
        val time =
            text(raw["IPTC/Time Created"])?.let { IPTC_TIME.matchEntire(it) }
                ?: return TagDateTime(day.atStartOfDay(), null)
        val (h, mi, s, off) = time.destructured
        val local = dateTime { day.atTime(h.toInt(), mi.toInt(), s.toInt()) } ?: return null
        return TagDateTime(local, offset(off))
    }

    fun gpsTime(): LocalDateTime? {
        val date = text(raw["GPS/GPS Date Stamp"])?.replace(':', '-') ?: return null
        val parts = raw["GPS/GPS Time-Stamp"]?.split(' ')?.map(::rational) ?: return null
        if (parts.size != 3) return null
        val (h, m, s) = parts.map { it?.toDouble() ?: return null }
        val day = dateTime { LocalDate.parse(date) } ?: return null
        return day.atStartOfDay().plusNanos(((h * 3600 + m * 60 + s) * 1e9).toLong())
    }

    fun exifPosition(): GeoPoint? {
        val latitude = dms(raw["GPS/GPS Latitude"], raw["GPS/GPS Latitude Ref"], negative = "S") ?: return null
        val longitude = dms(raw["GPS/GPS Longitude"], raw["GPS/GPS Longitude Ref"], negative = "W") ?: return null
        return GeoPoint(latitude, longitude)
    }

    private fun dms(value: String?, ref: String?, negative: String): Double? {
        val parts = value?.split(' ')?.map { rational(it)?.toDouble() ?: return null } ?: return null
        val degrees = parts[0] + (parts.getOrNull(1) ?: 0.0) / 60 + (parts.getOrNull(2) ?: 0.0) / 3600
        return if (ref?.trim()?.uppercase() == negative) -degrees else degrees
    }

    fun iso6709(value: String?): GeoPoint? {
        val match = ISO_6709.find(value ?: return null) ?: return null
        return GeoPoint(match.groupValues[1].toDouble(), match.groupValues[2].toDouble())
    }

    fun motionVideoLength(): Long? {
        raw["XMP/GCamera:MicroVideoOffset"]?.toLongOrNull()?.let { return it }
        val item =
            raw.values.entries.firstOrNull { (key, value) ->
                key.startsWith("XMP/Container:Directory[") && key.endsWith("/Item:Semantic") && value == "MotionPhoto"
            } ?: return null
        return raw["${item.key.removeSuffix("/Item:Semantic")}/Item:Length"]?.toLongOrNull()?.takeIf { it > 0 }
    }

    fun firstEndingWith(vararg suffixes: String): String? =
        suffixes.firstNotNullOfOrNull { suffix ->
            raw.values.entries
                .firstOrNull { it.key.endsWith(suffix) }
                ?.value
        }

    /** Calendar-invalid values (month 13, February 30) are malformed, hence absent. */
    private inline fun <T> dateTime(parse: () -> T): T? =
        try {
            parse()
        } catch (_: java.time.DateTimeException) {
            null
        } catch (_: DateTimeParseException) {
            null
        }

    private companion object {
        val EXIF_DATE = Regex("(\\d{4})[:-](\\d{2})[:-](\\d{2})[ T](\\d{2}):(\\d{2}):(\\d{2}).*")
        val IPTC_TIME = Regex("(\\d{2}):?(\\d{2}):?(\\d{2})([+-]\\d{2}:?\\d{2})?")
        val ISO_6709 = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)")
        val COMPACT_OFFSET = Regex("([+-]\\d{2})(\\d{2})$")
        val QUICKTIME_EPOCH: Instant = Instant.parse("1904-01-01T00:00:00Z")
    }
}
