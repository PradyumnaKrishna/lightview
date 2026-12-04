// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Only the Android engine's `work/` package names WorkManager or JobScheduler, so every
 * background run, job and timed resume goes through `Schedule`. Comments may name them.
 */
class SchedulingArchitectureTest {
    private val root = File("../..").canonicalFile
    private val android = root.resolve("engine/android/src/main/kotlin/in/onpy/lightview/engine/android")

    @Test
    fun `only the scheduler names WorkManager or JobScheduler`() {
        val code = Regex("""\b(WorkManager|JobScheduler)\b""")
        val (work, others) =
            android
                .walk()
                .filter { it.isFile && it.extension == "kt" }
                .partition { it.parentFile.name == "work" }
        val found =
            others.flatMap { file ->
                file
                    .readLines()
                    .filterNot { line -> listOf("*", "/*", "//").any { line.trimStart().startsWith(it) } }
                    .filter { code.containsMatchIn(it) }
                    .map { "${file.relativeTo(root)}: ${it.trim()}" }
            }

        assertTrue(work.any { code.containsMatchIn(it.readText()) }, "found no scheduler in work/")
        assertTrue(others.size >= 30, "scanned only ${others.size} files")
        assertEquals(emptyList(), found)
    }
}
