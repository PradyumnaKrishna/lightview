// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.metadata

import `in`.onpy.lightview.engine.source.MediaKind
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaRulesTest {
    private val modified = Instant.parse("2020-01-01T00:00:00Z")

    private fun derive(vararg tags: Pair<String, String>, kind: MediaKind = MediaKind.Image, zone: String = "UTC") =
        MediaRules.derive(RawTags(mapOf(*tags)), kind, modified, ZoneId.of(zone))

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
}
