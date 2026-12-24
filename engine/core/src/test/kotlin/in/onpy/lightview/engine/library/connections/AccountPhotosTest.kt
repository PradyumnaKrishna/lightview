// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.MutableClock
import java.nio.file.Files
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccountPhotosTest {
    private val clock = MutableClock()
    private var google: String? = "first"
    private var asked = 0
    private val photos =
        AccountPhotos(Files.createTempDirectory("photos").toFile(), clock) {
            asked++
            google?.toByteArray()
        }

    private fun shown() = photos.of("me@example.com")?.readText()

    @Test
    fun `a picture is fetched once, and again after a month`() {
        assertEquals("first", shown())
        google = "second"
        assertEquals("first", shown())
        assertEquals(1, asked)

        clock.advance(Duration.ofDays(31))

        assertEquals("second", shown())
    }

    @Test
    fun `an old picture stays while Google can't be asked, and goes with its account`() {
        shown()
        clock.advance(Duration.ofDays(31))
        google = null
        assertEquals("first", shown())

        photos.forget("me@example.com")

        assertNull(shown())
    }
}
