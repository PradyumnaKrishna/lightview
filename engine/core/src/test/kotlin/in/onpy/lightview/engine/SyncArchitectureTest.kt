// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Who may write what in Drive's app data and the daily budget,
 * checked in the sources as [ReadOnlyArchitectureTest] checks reads: the key files
 * (keyring, epochs, cards) and deletion marks only from the key code, no app-data write
 * from the Android engine, and download budget reserved only where it is metered.
 */
class SyncArchitectureTest {
    private val root = File("../..").canonicalFile
    private val main = "engine/core/src/main/kotlin/in/onpy/lightview/engine"
    private val android = "engine/android/src/main/kotlin"

    private fun sources(vararg dirs: String) =
        dirs.flatMap { dir ->
            root
                .resolve(dir)
                .walk()
                .filter { it.isFile && it.extension == "kt" }
                .toList()
        }

    private fun found(files: List<File>, pattern: Regex) =
        files.flatMap { file -> pattern.findAll(file.readText()).map { "${file.relativeTo(root)}: ${it.value}" } }

    @Test
    fun `only the key code writes key files or deletion marks`() {
        val keyCode = setOf("Keys.kt", "Epoch.kt", "SyncKey.kt", "Deletion.kt").map { "$main/sync/$it" }
        // The calls that write them, and a create or update named as one.
        val writes =
            Regex(
                """\b(Deletion\.write|Card\.write|joinLibrary)\(|\.(create|update)\(\s*(Keyring\.FILE|(Epoch\.|Deletion\.)?PREFIX)""",
            )
        val (own, others) = sources(main, android).partition { it.relativeTo(root).path in keyCode }

        assertTrue(found(own, writes).size >= 4, "found only ${found(own, writes)}")
        assertEquals(emptyList(), found(others, writes))
    }

    @Test
    fun `the Android engine writes nothing to app data itself`() {
        val files = sources(android)
        val text = files.joinToString("\n") { it.readText() }
        // Every name the Android engine gives an app-data client.
        val clients =
            Regex("""\b(\w+): AppData\b|\bval (\w+) = \w*AppData\(""")
                .findAll(text)
                .map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                .toSet()
        val writes = Regex("""\b(${clients.joinToString("|")})\.(create|update|delete)\(""")

        assertTrue(clients.size >= 2, "found only $clients")
        assertEquals(emptyList(), found(files, writes))
    }

    @Test
    fun `download budget is reserved only where reads are metered`() {
        val reserves = Regex("""\.reserve\(|\bspend\(""")
        val allowed = listOf("$main/budget/", "$main/pipeline/StageRunner.kt")
        val outside =
            sources(main, android).filterNot { file ->
                allowed.any { file.relativeTo(root).path.startsWith(it) }
            }

        assertTrue(outside.size >= 100, "scanned only ${outside.size} files")
        assertEquals(emptyList(), found(outside, reserves))
    }
}
