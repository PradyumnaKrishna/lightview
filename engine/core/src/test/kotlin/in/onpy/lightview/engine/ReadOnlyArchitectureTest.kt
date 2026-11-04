// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceFile
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The cloud library is only ever read. These checks fail the build
 * when a write path appears in the source contracts or in the code that reaches the cloud.
 * Saves and exports write to the phone's Downloads, outside these layers.
 */
class ReadOnlyArchitectureTest {
    private val root = File("../..").canonicalFile

    @Test
    fun `the source contracts can only read`() {
        assertEquals(setOf("getRoot", "list", "open", "probe"), methodsOf(MediaSource::class.java))
        assertEquals(setOf("getSize", "getBytesReceived", "read", "close"), methodsOf(SourceFile::class.java))
    }

    private fun methodsOf(type: Class<*>) =
        type.methods
            .filterNot {
                it.isSynthetic
            }.map { it.name.removeSuffix("\$default") }
            .toSet()

    @Test
    fun `nothing that reaches the cloud calls a write`() {
        val cloudCode =
            root.resolve("engine/android/src/main/kotlin").walk().filter { "/source/" in it.path } +
                root.resolve("engine/core/src/main/kotlin/in/onpy/lightview/engine/source").walk() +
                root.resolve("engine/rcbridge").walk().filter { it.extension == "go" && !it.name.endsWith("_test.go") }
        val files = cloudCode.filter { it.isFile }.toList()
        val writes =
            Regex(
                """openOutputStream|"w[ta]?"|"rw[t]?"|(create|delete|rename|move|copy)Document|FLAG_GRANT_WRITE|operations\.|\.(Put|Mkdir|Rmdir|Purge|Remove|Move|Copy|SetModTime|Update)\(""",
            )
        val found =
            files
                .flatMap { file ->
                    writes.findAll(file.readText()).map { "${file.relativeTo(root)}: ${it.value}" }
                }

        assertTrue(files.size >= 5, "scanned only ${files.size} files")
        assertEquals(emptyList(), found)
    }
}
