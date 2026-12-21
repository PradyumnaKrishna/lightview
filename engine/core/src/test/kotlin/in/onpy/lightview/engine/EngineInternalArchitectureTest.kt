// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the engine's JVM modules make public only for each other stays theirs: the root build opts them in, and
 * nothing on the Android side, in the runtimes or in the hosts names the annotation or opts in on its own. So a host
 * can't, say, install a model pack the user never accepted the licence for.
 */
class EngineInternalArchitectureTest {
    private val root = Sources.root

    private fun files(dir: String, kept: (File) -> Boolean) =
        root
            .resolve(dir)
            .walk()
            .onEnter { it.name != "build" && !it.name.startsWith(".") }
            .filter { it.isFile && kept(it) }
            .toList()

    private fun naming(files: List<File>) =
        files.filter { "EngineInternal" in it.readText() }.map { it.relativeTo(root).path }

    @Test
    fun `only the engine's JVM modules use what is public for them alone`() {
        val outside =
            listOf("engine/android", "engine/ml", "app/android").flatMap { dir ->
                files(dir) { it.extension in setOf("kt", "kts") }
            }
        val builds = Sources.modules.flatMap { dir -> files(dir) { it.name.endsWith(".gradle.kts") } }

        assertTrue(outside.size >= 100, "scanned only ${outside.size} files")
        assertTrue(builds.size >= 7, "scanned only ${builds.size} build files")
        assertTrue("EngineInternal" in root.resolve("build.gradle.kts").readText(), "the root build no longer opts in")
        assertEquals(emptyList(), naming(outside) + naming(builds))
    }
}
