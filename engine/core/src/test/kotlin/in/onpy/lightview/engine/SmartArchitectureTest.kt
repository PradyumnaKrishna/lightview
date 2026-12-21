// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The smart features read kept masters and the phone's own photos only, never a download: nothing under
 * `smart` imports a source, anything from the library but a kept master's result, the viewer's reads (`browse`),
 * the Android engine's readers of originals, or the stages' runners.
 * The names of the reads that download, and of the master files without their kept row, are a second net.
 */
class SmartArchitectureTest {
    private val root = File("../..").canonicalFile

    private fun sources(dir: String) = File(root, dir).walk().filter { it.isFile && it.extension == "kt" }.toList()

    private fun allowed(import: String) =
        when {
            import.startsWith("$ROOT.source.") -> false
            import.startsWith("$ROOT.browse.") -> false
            import.startsWith("$ROOT.library.") -> import in LIBRARY
            import.startsWith("$ROOT.android.media.") -> import in ANDROID_MEDIA
            else -> RUNNERS.none { import == it || import.startsWith("$it.") }
        }

    private fun breaches(files: List<File>, words: List<String>): List<String> {
        val named = Regex("""\b(${words.joinToString("|")})\b""")
        return files.flatMap { file ->
            val (imports, code) = file.readLines().map { it.replace("`", "") }.partition { it.startsWith("import ") }
            val text = code.joinToString("\n").replace(COMMENTS, "")
            val found =
                imports.map { it.removePrefix("import ").substringBefore(" as ") }.filterNot(::allowed) +
                    (QUALIFIED.findAll(text) + named.findAll(text)).map { it.value }
            found.map { "${file.relativeTo(root)}: $it" }
        }
    }

    @Test
    fun `smart features reach no read that downloads`() {
        val core = sources("engine/core/src/main/kotlin/in/onpy/lightview/engine/smart")
        val android = sources("engine/android/src/main/kotlin/in/onpy/lightview/engine/android/smart")

        assertTrue(core.size >= 25 && android.size >= 3, "scanned only ${core.size} and ${android.size} files")
        // FaceCrops still reads masters through PreviewFiles.
        assertEquals(emptyList(), breaches(core, WORDS + "PreviewFiles") + breaches(android, WORDS))
    }

    private companion object {
        const val ROOT = "in.onpy.lightview.engine"
        val LIBRARY = setOf("$ROOT.library.previews.OpenedMaster", "$ROOT.library.previews.MASTER_KEPT")
        val ANDROID_MEDIA = setOf("$ROOT.android.media.sampleSize", "$ROOT.android.media.toPixels")
        val RUNNERS = listOf("$ROOT.work.StageRunner", "$ROOT.work.FileStage")
        val QUALIFIED = Regex("""\bengine\.(source|library|browse|android\.media)\.""")
        val COMMENTS = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val WORDS = listOf("Masters", "openMaster", "fetchMasters", "MediaSource", "SourceFile", "OwnerReadRules")
    }
}
