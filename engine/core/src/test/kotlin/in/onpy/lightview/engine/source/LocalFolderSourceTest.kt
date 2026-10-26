// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import kotlinx.coroutines.test.runTest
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
    fun `walks nested folders with root-relative locators and reads at an offset`() =
        runTest {
            root.resolve("2024/trip").createDirectories()
            root.resolve("2024/trip/IMG 1.jpg").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
            root.resolve("top.mp4").writeBytes(byteArrayOf(9))
            val source = LocalFolderSource(root)

            val entries = mutableListOf<SourceEntry>()
            val result = source.walk { entries += it }

            assertIs<WalkResult.Complete>(result)
            assertEquals(setOf("2024/trip/IMG 1.jpg", "top.mp4"), entries.map { it.locator }.toSet())
            assertEquals("2024/trip", entries.single { it.name == "IMG 1.jpg" }.parentPath)

            val tail = ByteBuffer.allocate(10)
            source.open("2024/trip/IMG 1.jpg").use { assertEquals(2, it.read(3, tail)) }
            assertEquals(listOf<Byte>(4, 5), tail.flip().let { buf -> List(buf.remaining()) { buf.get() } })
        }

    @Test
    fun `missing root is an incomplete walk, not an empty library`() =
        runTest {
            val result = LocalFolderSource(Files.createTempDirectory("lv").resolve("gone")).walk { }

            assertEquals(WalkResult.Incomplete(listOf(""), SourceError.NotFound), result)
        }
}
