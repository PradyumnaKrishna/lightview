// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import java.time.Instant

/** Reads [rules] and [conditions] at each look, so a test may change them between two. */
internal fun testContext(
    rules: () -> Rules,
    conditions: () -> Conditions,
    looked: (List<StageState>, Set<StageId>, Instant) -> Unit = { _, _, _ -> },
): Pipeline.Context =
    object : Pipeline.Context {
        override fun rules() = rules.invoke()

        override fun conditions() = conditions.invoke()

        override fun looked(states: List<StageState>, stalled: Set<StageId>, at: Instant) =
            looked.invoke(states, stalled, at)
    }
