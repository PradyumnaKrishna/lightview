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
 * Saves and exports write to the phone, outside these layers. DriveSource must send
 * nothing but GET.
 *
 * The one exception is `sync/`, which writes to Drive's hidden app-data folder only: it
 * creates files there and nowhere else, and lists only that space.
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
            root.resolve("engine/core/src/main/kotlin/in/onpy/lightview/engine/source").walk() +
                root.resolve("engine/core/src/main/kotlin/in/onpy/lightview/engine/crypt").walk()
        val files = cloudCode.filter { it.isFile }.toList()
        val writes =
            Regex(
                // A request body (every OkHttp write but DELETE needs one), DELETE, a method by
                // name, and file write modes.
                """openOutputStream|requestMethod|RequestBody|\.(post|patch|delete|method)\(|"w[ta]?"|"rw[t]?"""",
            )
        val found =
            files
                .flatMap { file ->
                    writes.findAll(file.readText()).map { "${file.relativeTo(root)}: ${it.value}" }
                }

        assertTrue(files.size >= 8, "scanned only ${files.size} files")
        assertEquals(emptyList(), found)
    }

    @Test
    fun `sync writes only to the app data folder`() {
        val sync =
            root
                .resolve("engine/core/src/main/kotlin/in/onpy/lightview/engine/sync")
                .walk()
                .filter { it.isFile }
                .joinToString("\n") { it.readText() }
        // Every query that lists files or changes; uploads name their parent instead.
        val listings =
            Regex(""""(\${'$'}api/)?(files\?|changes[?/])[^"\n]*"""")
                .findAll(sync)
                .map { it.value }
                .filterNot { "uploadType" in it }
                .toList()

        assertTrue(listings.size >= 3, "found only $listings")
        assertTrue(listings.all { "spaces=\$SPACE" in it }, "a listing outside app data: $listings")
        assertEquals(1, Regex("""put\("parents"""").findAll(sync).count())
        assertTrue("""put("parents", JSONArray().put(SPACE))""" in sync, "files are created outside app data")
        assertTrue("""const val SPACE = "appDataFolder"""" in sync)
    }
}
