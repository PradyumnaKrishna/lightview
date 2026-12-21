// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class LocalFolderSourceTest {
    @TempDir
    lateinit var root: Path

    @Test
    fun `lists one folder with root-relative locators and reads at an offset`() {
        root.resolve("2024/trip").createDirectories()
        root.resolve("2024/trip/IMG 1.jpg").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        root.resolve("top.mp4").writeBytes(byteArrayOf(9))
        val source = LocalFolderSource(root)

        val top = assertIs<Listing.Listed>(source.list(source.root))
        val trip = assertIs<Listing.Listed>(source.list(SourceDir("2024/trip", "2024/trip")))

        assertEquals(listOf("top.mp4") to listOf(SourceDir("2024", "2024")), top.files.map { it.locator } to top.dirs)
        assertEquals("2024/trip" to "2024/trip/IMG 1.jpg", trip.files.single().let { it.parentPath to it.locator })

        val tail = ByteBuffer.allocate(10)
        source.open("2024/trip/IMG 1.jpg").use { assertEquals(2, it.read(3, tail)) }
        assertEquals(listOf<Byte>(4, 5), tail.flip().let { buf -> List(buf.remaining()) { buf.get() } })
    }

    @Test
    fun `missing root fails to list, rather than listing an empty library`() {
        val source = LocalFolderSource(Files.createTempDirectory("lv").resolve("gone"))

        assertEquals(Listing.Failed(SourceError.NotFound), source.list(source.root))
    }
}
