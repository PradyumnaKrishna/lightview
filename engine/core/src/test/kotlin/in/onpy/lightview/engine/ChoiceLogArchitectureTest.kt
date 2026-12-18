// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Only `ChoiceLog` writes the choice log and what records it, checked in the sources: `internal` can't hold it, as
 * it covers all of the core, and sync's stores hold `user.db` itself.
 */
class ChoiceLogArchitectureTest {
    private val root = File("../..").canonicalFile
    private val main = "engine/core/src/main/kotlin/in/onpy/lightview/engine"
    private val choices = "$main/data/choices/"

    private val sources =
        listOf(main, "engine/android/src/main/kotlin")
            .flatMap { dir -> root.resolve(dir).walk().filter { it.extension == "kt" } }

    private fun found(files: List<File>, pattern: Regex) =
        files.flatMap { file -> pattern.findAll(file.readText()).map { "${file.relativeTo(root)}: ${it.value}" } }

    @Test
    fun `only ChoiceLog writes the log, its clock, held operations, generations and what sync received`() {
        val writes =
            Regex(
                """\.(putOp|setClock|bumpGeneration|setFoldedWith|released|setGeneration|markReceived)\(|\.hold\(\s*Choice_held""",
            )
        val (own, others) = sources.partition { it.relativeTo(root).path == "${choices}ChoiceLog.kt" }

        assertTrue(found(own, writes).size >= 7, "found only ${found(own, writes)}")
        assertEquals(emptyList(), found(others, writes))
    }

    @Test
    fun `nothing outside the choices writes through the log`() {
        val others = sources.filterNot { it.relativeTo(root).path.startsWith(choices) }
        val held =
            Regex("""\b(\w+): ChoiceLog\b""")
                .findAll(others.joinToString("\n") { it.readText() })
                .map { "\\b${it.groupValues[1]}" }
        val receivers = (held + "\\.log").joinToString("|")

        assertEquals(emptyList(), found(others, Regex("""($receivers)\.(write|hold|releaseHeld)\(""")))
    }
}
