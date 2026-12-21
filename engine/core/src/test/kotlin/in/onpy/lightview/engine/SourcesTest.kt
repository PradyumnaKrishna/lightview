// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class SourcesTest {
    @Test
    fun `the module list is every engine directory with a build file`() {
        val built =
            Sources.root
                .resolve("engine")
                .listFiles()!!
                .filter { it.resolve("build.gradle.kts").isFile }
                .map { "engine/${it.name}" }

        assertEquals(built.sorted(), Sources.modules.sorted())
    }

    @Test
    fun `a named root without Kotlin fails its scan`() {
        assertFails { Sources.kotlin("engine/core/src/main/sqldelight") }
    }
}
