// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags
import kotlin.test.Test
import kotlin.test.assertEquals

class RawTagsTest {
    @Test
    fun `values with control characters round-trip through the kept dump`() {
        val tags =
            RawTags(
                mapOf(
                    "Exif IFD0/Image Description" to "line one\r\nline two\rthree\ttab \\ backslash",
                    "XMP/dc:description[1]" to "東京 🎉",
                ),
            )

        assertEquals(tags, RawTags.decode(tags.encode()))
    }
}
