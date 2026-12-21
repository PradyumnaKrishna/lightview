// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.preview

import `in`.onpy.lightview.engine.source.FakeMediaSource
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

class LargePreviewTest {
    private val source = FakeMediaSource()

    private fun previewOf(bytes: ByteArray): ByteArray? {
        source.put("photo", bytes)
        return source.open("photo").use { LargePreview.read(it) }
    }

    @Test
    fun `a camera JPEG's MPF preview is read without its EXIF`() {
        val withExif = previewJpeg(1920, 1280, size = 300_000, exif = true)

        val read = previewOf(mpfJpeg(withExif, type = 0x010002))

        assertContentEquals(previewJpeg(1920, 1280, size = 300_000 - 54), read)
    }

    @Test
    fun `a camera JPEG's MPF preview after its EXIF segment is found, and its bytes are read`() {
        val preview = previewJpeg(1920, 1280, size = 300_000)

        assertContentEquals(preview, previewOf(mpfJpeg(preview, type = 0x010002, exif = true)))
    }

    @Test
    fun `an Ultra HDR gain map is not a preview`() {
        assertNull(previewOf(mpfJpeg(previewJpeg(2000, 1500, size = 300_000), type = 0)))
    }
}
