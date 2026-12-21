// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Android engine and the hosts run on the dispatchers they are given, so a test can swap them.
 * Only [OWNERS] name `Dispatchers.IO` or `Dispatchers.Default`: the one that builds `Basics.io`, the
 * process scope with the engine's creation, and the hosts' one hop off the main thread. Core holds the
 * same rule through detekt's `InjectDispatcher`, which needs type resolution the Android modules lack.
 * The other files that still name one are listed in [KNOWN] with their counts, which may only go down.
 * Comment lines may name them.
 */
class DispatcherArchitectureTest {
    private val root = File("../..").canonicalFile

    @Test
    fun `only the owners name a dispatcher`() {
        val files =
            ROOTS.flatMap { dir ->
                root
                    .resolve(dir)
                    .walk()
                    .filter { it.isFile && it.extension == "kt" }
                    .toList()
            }
        val uses =
            files
                .filterNot { it.nameWithoutExtension in OWNERS }
                .associate { file ->
                    file.nameWithoutExtension to
                        file
                            .readLines()
                            .filterNot { line -> COMMENT.any { line.trimStart().startsWith(it) } }
                            .sumOf { DISPATCHER.findAll(it).count() }
                }.filterValues { it > 0 }
                .toSortedMap()

        assertTrue(files.size >= 50, "scanned only ${files.size} files")
        assertTrue(
            OWNERS.all { owner ->
                files.any {
                    it.nameWithoutExtension == owner &&
                        DISPATCHER.containsMatchIn(it.readText())
                }
            },
            "an owner no longer names a dispatcher",
        )
        assertEquals(KNOWN, uses)
    }

    private companion object {
        val ROOTS = listOf("engine/android/src/main/kotlin", "app/android/app/src/main/kotlin")
        val OWNERS = setOf("AndroidPorts", "EngineHost", "Streaming")
        val DISPATCHER = Regex("""\bDispatchers\.(IO|Default)\b""")
        val COMMENT = listOf("*", "/*", "//")
        val KNOWN =
            sortedMapOf(
                "DriveAccess" to 4,
                "ModelDownloadJobService" to 1,
                "Originals" to 3,
                "PhoneJobService" to 1,
                "PipelineJobService" to 1,
                "PipelineWorker" to 2,
            )
    }
}
