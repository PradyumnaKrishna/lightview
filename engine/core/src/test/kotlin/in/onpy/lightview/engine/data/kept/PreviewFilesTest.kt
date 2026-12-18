// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.kept

import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PreviewFilesTest {
    @TempDir
    lateinit var root: File

    @Test
    fun `a preview whose write fails leaves no temporary file in its folder`() {
        val files = PreviewFiles(File(root, "masters"), File(root, "thumbnails"))
        // A folder where the master goes, so the written file can't be renamed onto it.
        val target = files.master("a.jpg").apply { mkdirs() }

        assertFailsWith<IllegalStateException> { files.write(target, ByteArray(10)) }

        assertEquals(emptyList(), target.parentFile.list()!!.filter { it.endsWith(".tmp") })
    }
}
