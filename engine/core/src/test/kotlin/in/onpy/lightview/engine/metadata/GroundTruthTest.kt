// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.budget.DownloadBudget
import `in`.onpy.lightview.engine.places.Places
import `in`.onpy.lightview.engine.preview.EmbeddedPreview
import `in`.onpy.lightview.engine.readDetails
import `in`.onpy.lightview.engine.scan.Scanner
import `in`.onpy.lightview.engine.source.LocalFolderSource
import `in`.onpy.lightview.engine.source.MediaKind
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail

/**
 * ExifTool is the extractor Immich's server uses. Its tags are mapped to Immich's date
 * priority independently of [MediaRules], so a rule that picks the wrong tag shows up.
 */
class GroundTruthTest {
    private val fixtures = File(System.getProperty("lightview.fixtures") ?: ".cache/fixtures")

    private val places = Places.load(File(System.getProperty("lightview.places")).inputStream())
    private val zoneAt = { p: GeoPoint -> places.zoneAt(p.latitude, p.longitude) }

    /** Accepted differences, keyed by "path field". */
    private val known =
        mapOf(
            "public/heic/Issue 487.heic date" to
                "metadata-extractor finds no Exif item in this HEIF; falls back to the file time",
            "public/heic/Issue 487.heic size" to "same file: its item properties are not read",
            "public/jpg/LG G3.jpg thumbnail" to
                "metadata-extractor reports no offset for this EXIF thumbnail; the grid waits for the master",
            "generated/misc/scan.tif size" to
                "a TIFF's size is IFD0's Image Width and Height, which the rules do not read; the date is compared",
            "generated/videos/with-location.mp4 date" to
                "ExifTool's geolocation does not read this file's ISO 6709 position, so it keeps the UTC date; " +
                "ours is 14:00 in Mumbai (MediaRulesTest covers the rule)",
            "generated/videos/IMG_0042.MOV live" to
                "metadata-extractor skips ExifTool-written Keys in an ffmpeg MOV; Apple's own MOVs are read " +
                "(public/mov/apple-livephoto-quicktime.mov)",
        )

    @Test
    fun `extraction agrees with ExifTool on every fixture`() {
        val truthFile = File(fixtures, "ground-truth.json")
        assumeTrue(truthFile.isFile, "fixtures not built; run tools/fixtures/build.sh")

        val truth = org.json.JSONArray(truthFile.readText())
        val source = LocalFolderSource(fixtures.toPath())
        val mismatches = mutableListOf<String>()
        var compared = 0

        for (i in 0 until truth.length()) {
            val entry = truth.getJSONObject(i)
            // ExifTool names each file as build.sh walked it, absolute in the checkout that built them.
            val sourceFile = entry.getString("SourceFile")
            val path = FIXTURE_PATH.find(sourceFile)?.value ?: error("not a fixture: $sourceFile")
            val kind = MediaKind.fromName(path) ?: continue
            val file = File(fixtures, path)
            val tags =
                when (val read = source.open(path).use { TagReader.read(it) }) {
                    is TagReadResult.Read -> {
                        read.tags
                    }

                    // Unparseable files fall back to the modified time; ExifTool must also lack a date.
                    is TagReadResult.Unreadable -> {
                        if (expectedDate(entry) !=
                            null
                        ) {
                            mismatches += "$path unreadable (${read.reason}) but ExifTool has a date"
                        }
                        continue
                    }

                    is TagReadResult.SourceFailed -> {
                        error("local fixture read failed: ${read.failure}")
                    }
                }
            val actual =
                MediaRules.derive(
                    tags,
                    kind,
                    Instant.ofEpochMilli(file.lastModified()),
                    ZoneOffset.UTC,
                    zoneAt,
                )
            compared++

            fun check(field: String, expected: Any?, matches: Boolean) {
                val key = "$path $field"
                if (!matches && key !in known) mismatches += "$key: expected $expected, got ${describe(field, actual)}"
            }

            // ExifTool's geolocation (nearest town, as ours) gives an independent zone. A UTC
            // date (video header, GPS clock) then reads as the wall clock in that zone, and a
            // wall clock without an offset of its own gets that zone's offset.
            val zone =
                entry.optString("ExifTool:GeolocationTimeZone").ifEmpty { null }?.takeIf {
                    actual.latitude !=
                        null
                }
            val dateTag = expectedDateTag(entry)
            val tagged = dateTag?.let { parseExifToolDate(entry.optString(it)) }
            val ownOffset =
                OFFSET_TAGS.any(entry::has) ||
                    dateTag?.let { OFFSET_SUFFIX.containsMatchIn(entry.optString(it)) } == true
            val expectedLocal =
                if (zone != null && tagged != null && dateTag in UTC_TAGS) {
                    LocalDateTime.ofInstant(tagged.toInstant(ZoneOffset.UTC), ZoneId.of(zone))
                } else {
                    tagged
                }
            if (zone != null && expectedLocal != null && !ownOffset) {
                val offset =
                    ZoneId
                        .of(zone)
                        .rules
                        .getValidOffsets(expectedLocal)
                        .firstOrNull()
                check("offset", "$zone ($offset)", actual.utcOffsetMinutes == offset?.totalSeconds?.div(60))
            }

            expectedLocal?.let { expected ->
                val got = actual.localDateTime
                val sameSecond = got.withNano(0) == expected.withNano(0)
                val subSecondOk = expected.nano == 0 || abs(got.nano - expected.nano) < 1_000_000
                check("date", expected, sameSecond && subSecondOk)
            } ?: check("date", "file modified time", actual.dateSource == "FileModified")

            expectedOrientation(entry, kind, path)?.let { check("orientation", it, actual.orientation == it) }

            val lat = entry.optDouble("Composite:GPSLatitude", Double.NaN)
            val lng = entry.optDouble("Composite:GPSLongitude", Double.NaN)
            if (!lat.isNaN() && !lng.isNaN() && !(lat == 0.0 && lng == 0.0)) {
                val ok =
                    actual.latitude?.let { abs(it - lat) < 1e-4 } == true &&
                        actual.longitude?.let { abs(it - lng) < 1e-4 } == true
                check("gps", "$lat,$lng", ok)
            }

            entry.optString("Composite:ImageSize").takeIf { it.isNotEmpty() }?.let { size ->
                val (w, h) = size.split(' ', 'x').map { it.toDouble().toInt() }
                check("size", "${w}x$h", actual.width == w && actual.height == h)
            }

            if (kind == MediaKind.Video) {
                val seconds = entry.optDouble("QuickTime:Duration", Double.NaN)
                if (!seconds.isNaN() &&
                    seconds > 0
                ) {
                    check(
                        "duration",
                        seconds,
                        actual.durationMs?.let { abs(it - seconds * 1000) < 50 } == true,
                    )
                }
            }

            if (entry.has("IFD1:ThumbnailOffset") && entry.has("IFD1:ThumbnailLength") && path.endsWith(".jpg")) {
                val expected = entry.getLong("IFD1:ThumbnailOffset") to entry.getInt("IFD1:ThumbnailLength")
                val located = EmbeddedPreview.locate(tags)
                check("thumbnail", expected, located?.let { it.offset to it.length } == expected)
            }

            if (entry.optString("XMP-GCamera:MotionPhoto") ==
                "1"
            ) {
                check("motion", "motion photo", actual.motionVideoLength != null)
            }
            entry.optString("XMP-GCamera:BurstID").takeIf { it.isNotEmpty() }?.let {
                check(
                    "burst",
                    it,
                    actual.burstId == it,
                )
            }
            entry.optString("Keys:ContentIdentifier").takeIf { it.isNotEmpty() }?.let {
                check(
                    "live",
                    it,
                    actual.livePhotoId == it,
                )
            }
        }

        println("Ground truth: compared $compared files, ${mismatches.size} mismatches")
        if (mismatches.isNotEmpty()) fail(mismatches.joinToString("\n", "Mismatches with ExifTool:\n"))
    }

    @Test
    fun `header reads of the fixtures stay small`() =
        runTest {
            assumeTrue(File(fixtures, "ground-truth.json").isFile, "fixtures not built; run tools/fixtures/build.sh")
            val catalog = TestCatalog()
            val budget = DownloadBudget(catalog.db, Long.MAX_VALUE)
            val source = LocalFolderSource(fixtures.resolve("public").toPath())
            val generated = LocalFolderSource(fixtures.resolve("generated").toPath())
            var files = 0
            for ((root, folder) in listOf("public" to source, "generated" to generated)) {
                val id =
                    catalog.db.transactionWithResult {
                        catalog.db.librarySourceQueries.insert("local", root, root)
                        catalog.db.librarySourceQueries
                            .lastInsertedId()
                            .executeAsOne()
                    }
                files += Scanner(catalog.db).scan(id, folder).added.toInt()
                readDetails(
                    catalog,
                    folder,
                    zoneAt = zoneAt,
                    sourceId = id,
                    budget = budget,
                    deviceZone = ZoneId.systemDefault(),
                )
            }
            val totalBytes = fixtures.resolve("public").walkFiles() + fixtures.resolve("generated").walkFiles()
            val perFile = budget.usedToday() / files
            println(
                "Header reads: ${budget.usedToday() / 1024} KiB for $files files ($perFile bytes each); files total ${totalBytes / 1024} KiB",
            )
            // Whole PNG/GIF/WebP files and one 2.8 MB XMP-laden JPEG dominate; still far below full downloads.
            kotlin.test.assertTrue(
                budget.usedToday() < totalBytes / 10,
                "header reads should be a small fraction of file sizes",
            )
        }

    private fun File.walkFiles(): Long = walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun describe(field: String, m: MediaMetadata): String =
        when (field) {
            "date" -> "${m.localDateTime} (${m.dateSource})"
            "offset" -> "${m.utcOffsetMinutes} min"
            "orientation" -> "${m.orientation}"
            "gps" -> "${m.latitude},${m.longitude}"
            "size" -> "${m.width}x${m.height}"
            "duration" -> "${m.durationMs} ms"
            "motion" -> "motionVideoLength=${m.motionVideoLength}"
            "burst" -> "${m.burstId}"
            "live" -> "${m.livePhotoId}"
            else -> m.toString()
        }

    private fun expectedDate(entry: JSONObject): LocalDateTime? =
        expectedDateTag(entry)?.let { parseExifToolDate(entry.optString(it)) }

    /** The tag Immich's date priority picks, in ExifTool's own tag names. */
    private fun expectedDateTag(entry: JSONObject): String? =
        listOf(
            "Composite:SubSecDateTimeOriginal",
            "Composite:SubSecCreateDate",
            "ExifIFD:DateTimeOriginal",
            "XMP-exif:DateTimeOriginal",
            "Keys:CreationDate",
            "ExifIFD:CreateDate",
            "XMP-xmp:CreateDate",
            "QuickTime:CreateDate",
            "Track1:MediaCreateDate",
            "XMP-photoshop:DateCreated",
            "Composite:DateTimeCreated",
            "Composite:GPSDateTime",
        ).firstOrNull { parseExifToolDate(entry.optString(it)) != null }

    private fun parseExifToolDate(text: String): LocalDateTime? {
        val match = EXIFTOOL_DATE.find(text) ?: return null
        val (y, mo, d, h, mi, s, frac) = match.destructured
        if (y.toInt() < 1850) return null
        val nanos = if (frac.isEmpty()) 0 else frac.padEnd(9, '0').take(9).toInt()
        return LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt(), nanos)
    }

    private fun expectedOrientation(entry: JSONObject, kind: MediaKind, path: String): Int? =
        when {
            kind == MediaKind.Video -> {
                entry.optDouble("Composite:Rotation", Double.NaN).takeIf { !it.isNaN() }?.let {
                    when (((it.toInt() % 360) + 360) % 360) {
                        0 -> 1
                        90 -> 6
                        180 -> 3
                        270 -> 8
                        else -> null
                    }
                }
            }

            // ExifTool reports HEIF orientation from irot inconsistently across versions; not compared.
            path.lowercase().endsWith(".heic") || path.lowercase().endsWith(".heif") -> {
                null
            }

            else -> {
                entry.optInt("IFD0:Orientation", 0).takeIf { it in 1..8 }
            }
        }

    private companion object {
        val EXIFTOOL_DATE = Regex("(\\d{4}):(\\d{2}):(\\d{2}) (\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d+))?")

        /** Dates ExifTool reports as UTC instants rather than wall clocks. */
        val UTC_TAGS = setOf("QuickTime:CreateDate", "Track1:MediaCreateDate", "Composite:GPSDateTime")

        /** Tags that give a file's offset itself, so no zone is inferred. */
        val OFFSET_TAGS = listOf("ExifIFD:OffsetTimeOriginal", "ExifIFD:OffsetTimeDigitized", "ExifIFD:OffsetTime")

        val FIXTURE_PATH = Regex("(?<![^/])(?:public|generated)/.+")

        val OFFSET_SUFFIX = Regex("(?:[+-]\\d{2}:?\\d{2}|Z)$")
    }
}
