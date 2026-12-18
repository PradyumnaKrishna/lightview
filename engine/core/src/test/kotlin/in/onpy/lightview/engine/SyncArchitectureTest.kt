// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Who may write what in Drive's app data and the daily budget, checked in the sources as
 * [ReadOnlyArchitectureTest] checks reads: the key files (epochs, cards) and deletion marks
 * only from the key code, no app-data write from `Sync`, its state and its stages or the Android engine, and
 * download budget reserved only where it is metered.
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
        val keyCode =
            setOf("epochs/Keys.kt", "crypto/Epoch.kt", "crypto/SyncKey.kt", "Deletion.kt").map {
                "$main/backup/sync/$it"
            }
        // The calls that write them, and a create or update named as one.
        val writes =
            Regex(
                """\b(Deletion\.write|Card\.write)\(|\.(create|update)\(\s*((Epoch\.|Deletion\.)?PREFIX|genesis\.name|epoch\.name)""",
            )
        val (own, others) = sources(main, android).partition { it.relativeTo(root).path in keyCode }

        assertTrue(found(own, writes).size >= 4, "found only ${found(own, writes)}")
        assertEquals(emptyList(), found(others, writes))
    }

    @Test
    fun `the sync's owners and the Android engine write nothing to app data themselves`() {
        val files =
            sources(android) +
                listOf("Sync.kt", "SyncState.kt", "SyncStages.kt").map { root.resolve("$main/backup/sync/$it") }
        val text = files.joinToString("\n") { it.readText() }
        val clients =
            Regex("""\b(\w+): AppData\b|\bval (\w+) = \w*AppData\(""")
                .findAll(text)
                .map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                .toSet()
        val writes = Regex("""\b(${clients.joinToString("|")})\.(create|createSealed|setProperties|update|delete)\(""")

        assertTrue(clients.size >= 2, "found only $clients")
        assertEquals(emptyList(), found(files, writes))
    }

    @Test
    fun `download budget is reserved only where reads are metered`() {
        val reserves = Regex("""\.reserve\(|\bspend\(""")
        val allowed = listOf("$main/source/budget/", "$main/work/StageRunner.kt")
        val outside =
            sources(main, android).filterNot { file ->
                allowed.any { file.relativeTo(root).path.startsWith(it) }
            }

        assertTrue(outside.size >= 100, "scanned only ${outside.size} files")
        assertEquals(emptyList(), found(outside, reserves))
    }
}
