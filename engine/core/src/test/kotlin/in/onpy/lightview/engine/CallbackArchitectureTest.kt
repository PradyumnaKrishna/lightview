// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import com.lemonappdev.konsist.api.Konsist
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A class takes at most two function-typed constructor parameters: past that, its collaborators
 * are anonymous callbacks no type names, which a port or the component itself should replace. The
 * classes over the limit are listed in [KNOWN] with their counts, which may only go down: a new one
 * fails, and so does a count that changed or a class that is gone but still listed.
 */
class CallbackArchitectureTest {
    @Test
    fun `classes take at most two function-typed constructor parameters`() {
        val over =
            MODULES
                .flatMap { Konsist.scopeFromProduction(it).classes(includeNested = true, includeLocal = false) }
                .associate { cls ->
                    cls.fullyQualifiedName!!.replace("`", "").removePrefix("$ROOT.") to
                        cls.primaryConstructor
                            ?.parameters
                            .orEmpty()
                            .count { it.type.isFunctionType }
                }.filterValues { it > LIMIT }
                .toSortedMap()

        assertEquals(KNOWN, over)
    }

    private companion object {
        const val ROOT = "in.onpy.lightview.engine"
        const val LIMIT = 2
        val MODULES = listOf("engine/core", "engine/ml", "engine/android")
        val KNOWN =
            sortedMapOf(
                "android.media.OwnerReads" to 4,
                "android.phone.PhoneWatch" to 4,
                "backup.sync.LibrarySync" to 3,
                "library.LibraryStages" to 7,
                "library.scan.PhoneIndex" to 4,
                "library.tidy.Maintenance" to 5,
                "smart.SmartFeatures" to 5,
                "smart.SmartFeaturesOnPhone" to 6,
                "system.health.Health" to 3,
                "work.Lanes" to 5,
                "work.NowActions" to 4,
                "work.Pipeline" to 4,
            )
    }
}
