// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import kotlin.test.Test
import kotlin.test.assertEquals

class PlacementTest {
    @Test
    fun `only a background group is not in front`() {
        val groups = listOf("/top-app", "/foreground", "/background", "/restricted", null)

        assertEquals(listOf(true, true, false, false, true), groups.map { Placement(it).inFront })
    }

    @Test
    fun `a CPU list counts its ranges and single CPUs`() {
        val lists = listOf("0-3", "\t0-4,6-7\n", "5", "0-7", "3-1", "")

        assertEquals(listOf(4, 7, 1, 8, null, null), lists.map(Placement::cpuCount))
    }
}
