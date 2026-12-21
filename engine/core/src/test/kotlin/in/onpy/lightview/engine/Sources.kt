// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.assertTrue

/** What the architecture tests read by path. */
internal object Sources {
    val root: File = File("../..").canonicalFile

    const val HOST = "app/android/app/src/main/kotlin"

    /** Every Gradle module, as `engine/core`, read from settings.gradle.kts so that a scan of them all misses none. */
    val modules: List<String> by lazy {
        val settings = root.resolve("settings.gradle.kts").readText()
        val included = Regex("""include\(([^)]*)\)""").find(settings)!!.groupValues[1]
        Regex(""""(:[\w:-]+)"""")
            .findAll(included)
            .map { it.groupValues[1].removePrefix(":").replace(':', '/') }
            .toList()
    }

    /**
     * The Kotlin files under each named root, a directory or a file. Each must hold one, so a package that moves
     * fails the scan that named it instead of leaving it empty.
     */
    fun kotlin(vararg roots: String): List<File> =
        roots.flatMap { path ->
            val files =
                root
                    .resolve(path)
                    .walk()
                    .filter { it.isFile && it.extension == "kt" }
                    .toList()
            assertTrue(files.isNotEmpty(), "$path holds no Kotlin")
            files
        }
}
