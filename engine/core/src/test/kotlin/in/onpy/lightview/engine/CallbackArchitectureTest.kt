// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import com.lemonappdev.konsist.api.Konsist
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A class takes at most two function-typed constructor parameters: past that, its collaborators
 * are anonymous callbacks no type names, which a port or the component itself should replace.
 */
class CallbackArchitectureTest {
    @Test
    fun `classes take at most two function-typed constructor parameters`() {
        val over =
            (Sources.modules.map { Konsist.scopeFromProduction(it) } + Konsist.scopeFromDirectory(Sources.HOST))
                .flatMap { it.classes(includeNested = true, includeLocal = false) }
                .associate { cls ->
                    cls.fullyQualifiedName!!.replace("`", "").removePrefix("$ROOT.") to
                        cls.primaryConstructor
                            ?.parameters
                            .orEmpty()
                            // Konsist looks for a type's declaration through the whole project, so only a
                            // type written as a function's is asked about.
                            .count { "->" in it.type.text && it.type.isFunctionType }
                }.filterValues { it > LIMIT }
                .toSortedMap()

        assertEquals(emptyMap(), over)
    }

    private companion object {
        const val ROOT = "in.onpy.lightview.engine"
        const val LIMIT = 2
    }
}
