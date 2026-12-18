// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import `in`.onpy.lightview.engine.source.MediaKind
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaRulesTest {
    private val modified = Instant.parse("2020-01-01T00:00:00Z")

    /** [placeZone] is the zone at any position in the tags, as the place table would give it. */
    private fun derive(
        vararg tags: Pair<String, String>,
        kind: MediaKind = MediaKind.Image,
        zone: String = "UTC",
        placeZone: String? = null,
    ) = MediaRules.derive(RawTags(mapOf(*tags)), kind, modified, ZoneId.of(zone)) { placeZone?.let(ZoneId::of) }

    private val paris =
        arrayOf(
            "GPS/GPS Latitude" to "48/1 51/1 24/1",
            "GPS/GPS Latitude Ref" to "N",
            "GPS/GPS Longitude" to "2/1 21/1 8/1",
            "GPS/GPS Longitude Ref" to "E",
        )

    @Test
    fun `a video's UTC date reads as the wall clock where it was filmed`() {
        val m =
            derive(
                "QuickTime/Creation Time" to "2025-01-23T08:30:00Z",
                "QuickTime Metadata/ISO 6709" to "+19.0760+072.8777/",
                kind = MediaKind.Video,
                placeZone = "Asia/Kolkata",
            )

        assertEquals(LocalDateTime.parse("2025-01-23T14:00:00"), m.localDateTime)
        assertEquals(Instant.parse("2025-01-23T08:30:00Z"), m.dateTimeOriginal)
        assertEquals(330, m.utcOffsetMinutes)
    }

    @Test
    fun `a position gives its zone's offset on that date, daylight saving included`() {
        val winter =
            derive("Exif SubIFD/Date/Time Original" to "2024:01:10 12:00:00", *paris, placeZone = "Europe/Paris")
        val summer =
            derive("Exif SubIFD/Date/Time Original" to "2024:07:10 12:00:00", *paris, placeZone = "Europe/Paris")

        assertEquals(60, winter.utcOffsetMinutes)
        assertEquals(120, summer.utcOffsetMinutes)
    }

    @Test
    fun `in the hour repeated when clocks go back, the GPS clock tells which it was`() {
        // 02:30 happened twice in Paris on 27 October 2024: at 00:30 and 01:30 UTC.
        val repeated = arrayOf("Exif SubIFD/Date/Time Original" to "2024:10:27 02:30:00", *paris)

        val second =
            derive(
                *repeated,
                "GPS/GPS Date Stamp" to "2024:10:27",
                "GPS/GPS Time-Stamp" to "1/1 30/1 0/1",
                placeZone = "Europe/Paris",
            )
        val unknown = derive(*repeated, placeZone = "Europe/Paris")

        assertEquals(60, second.utcOffsetMinutes)
        assertEquals(120, unknown.utcOffsetMinutes)
    }

    @Test
    fun `an offset tag outranks the zone at the position`() {
        val m =
            derive(
                "Exif SubIFD/Date/Time Original" to "2024:07:10 12:00:00",
                "Exif SubIFD/Time Zone Original" to "+05:30",
                *paris,
                placeZone = "Europe/Paris",
            )

        assertEquals(330, m.utcOffsetMinutes)
    }

    @Test
    fun `an offset tag fixes the capture instant without changing the wall clock`() {
        val m =
            derive(
                "Exif SubIFD/Date/Time Original" to "2025:07:14 18:32:10",
                "Exif SubIFD/Time Zone Original" to "+05:30",
            )

        assertEquals(LocalDateTime.parse("2025-07-14T18:32:10"), m.localDateTime)
        assertEquals(Instant.parse("2025-07-14T13:02:10Z"), m.dateTimeOriginal)
        assertEquals(330, m.utcOffsetMinutes)
    }

    @Test
    fun `the GPS clock implies the offset when no offset tag exists`() {
        val m =
            derive(
                "Exif SubIFD/Date/Time Original" to "2021:05:05 20:00:00",
                "GPS/GPS Date Stamp" to "2021:05:05",
                "GPS/GPS Time-Stamp" to "14/1 30/1 0/1",
            )

        assertEquals(330, m.utcOffsetMinutes)
    }

    @Test
    fun `an Apple creation date with offset outranks the UTC movie header`() {
        val m =
            derive(
                "QuickTime/Creation Time" to "2023-08-30T13:56:22Z",
                "QuickTime Metadata/Creation Date" to "2023-08-30T09:56:22-0400",
                kind = MediaKind.Video,
            )

        assertEquals(LocalDateTime.parse("2023-08-30T09:56:22"), m.localDateTime)
        assertEquals(-240, m.utcOffsetMinutes)
    }

    @Test
    fun `an unset QuickTime date falls back to the file time in the device zone`() {
        val m =
            derive("QuickTime/Creation Time" to "1904-01-01T00:00:00Z", kind = MediaKind.Video, zone = "Asia/Kolkata")

        assertEquals("FileModified", m.dateSource)
        assertEquals(LocalDateTime.parse("2020-01-01T05:30:00"), m.localDateTime)
        assertNull(m.utcOffsetMinutes)
    }

    @Test
    fun `exposure times read as a camera shows them`() {
        assertEquals("1/300", MediaRules.exposureText(Rational(10, 3000)))
        assertEquals("1/8000", MediaRules.exposureText(Rational(1, 8000)))
        assertEquals("0.5", MediaRules.exposureText(Rational(1, 2)))
        assertEquals("2", MediaRules.exposureText(Rational(20, 10)))
        assertNull(MediaRules.exposureText(Rational(0, 1)))
    }
}
