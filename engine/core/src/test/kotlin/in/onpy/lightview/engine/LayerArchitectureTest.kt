// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The core's groups depend downward only: a package imports from its own group or a lower one.
 * The imports that still point up are listed in [KNOWN]; the list may only shrink, so a new one
 * fails and so does one that is gone but still listed.
 */
class LayerArchitectureTest {
    private val main = File("../..").canonicalFile.resolve("engine/core/src/main/kotlin/in/onpy/lightview/engine")

    @Test
    fun `groups import only from their own or a lower group`() {
        val prefix = "`in`.onpy.lightview.engine."
        val packageLine = Regex("""^package ${Regex.escape(prefix)}([\w.]+)""", RegexOption.MULTILINE)
        val importLine =
            Regex("""^import ${Regex.escape(prefix)}([a-z]\w*(?:\.[a-z]\w*)*)\.[A-Z]""", RegexOption.MULTILINE)
        val files = main.walk().filter { it.isFile && it.extension == "kt" }.toList()
        val up =
            files
                .flatMap { file ->
                    val text = file.readText()
                    val from = packageLine.find(text)!!.groupValues[1]
                    importLine.findAll(text).map { from to it.groupValues[1] }.toList()
                }.filter { (from, to) -> rank(to) > rank(from) }
                .map { (from, to) -> "$from -> $to" }
                .toSortedSet()

        assertTrue(files.size >= 150, "scanned only ${files.size} files")
        assertEquals(KNOWN, up)
    }

    private fun rank(pkg: String): Int {
        val group = pkg.substringBefore('.')
        return ORDER.indexOf(GENERATED[group] ?: group).also { check(it >= 0) { "no layer for $pkg" } }
    }

    private companion object {
        val ORDER =
            listOf(
                "common",
                "source",
                "media",
                "models",
                "data",
                "work",
                "library",
                "smart",
                "browse",
                "backup",
                "system",
            )

        // SQLDelight's generated database packages.
        val GENERATED = mapOf("catalog" to "data", "kept" to "data", "user" to "data", "derived" to "data")

        val KNOWN =
            sortedSetOf(
                "backup.sync -> system.settings",
                "data.choices -> backup.file",
                "data.db -> library.scan",
                "data.db -> work",
                "library -> backup.file",
                "library -> browse.search",
                "media.preview -> library.previews",
                "models -> data.db",
                "models -> smart",
                "models -> smart.analysis",
                "models -> smart.people",
                "smart.people -> system.diagnostics",
                "source.budget -> catalog.db",
                "source.budget -> data.db",
                "work -> backup.sync.state",
                "work -> library.details",
                "work -> library.previews",
                "work -> system.settings",
            )
    }
}
