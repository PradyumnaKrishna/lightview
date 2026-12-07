// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ONNX Runtime and LiteRT live in `engine/ml` alone, behind the core's model ports. */
class RuntimeArchitectureTest {
    private val root = File("../..").canonicalFile

    @Test
    fun `only engine ml names an inference runtime`() {
        val runtimes = Regex("""\b(ai\.onnxruntime|com\.google\.ai\.edge\.litert|libs\.(onnxruntime|litert))\b""")
        val (ml, others) =
            listOf("engine", "app/android")
                .flatMap { dir ->
                    root
                        .resolve(dir)
                        .walk()
                        .onEnter { it.name != "build" && !it.name.startsWith(".") }
                        .filter { it.isFile && it.extension in setOf("kt", "kts") }
                }.partition { it.startsWith(root.resolve("engine/ml")) }
        val found = others.filter { runtimes.containsMatchIn(it.readText()) }.map { it.relativeTo(root).path }

        assertTrue(ml.count { runtimes.containsMatchIn(it.readText()) } >= 3, "found no runtime in engine/ml")
        assertEquals(emptyList(), found)
    }
}
