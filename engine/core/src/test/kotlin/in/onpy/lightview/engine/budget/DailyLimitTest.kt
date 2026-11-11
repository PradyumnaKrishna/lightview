// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.budget

import kotlin.test.Test
import kotlin.test.assertEquals

class DailyLimitTest {
    @Test
    fun `a limit stored before the options takes the largest option not above it`() {
        assertEquals(
            listOf(DailyLimit.OneGb, DailyLimit.OneGb, DailyLimit.FiveGb, DailyLimit.TenGb),
            listOf(500_000_000L, 3_000_000_000, 5_000_000_000, 50_000_000_000).map(DailyLimit::nearest),
        )
    }
}
