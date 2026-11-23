// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class NowActionTest {
    private val defaults = DataKind.ON_MOBILE_BY_DEFAULT

    @Test
    fun `check now on mobile data asks for details too, before the files it finds are listed`() =
        runBlocking {
            val kinds = NowAction.Check.consentNeeded(metered = true, onMobile = defaults) { false }

            assertEquals(setOf(DataKind.Details), kinds)
        }

    @Test
    fun `nothing is asked off a metered network`() =
        runBlocking {
            val kinds = NowAction.Check.consentNeeded(metered = false, onMobile = emptySet()) { true }

            assertEquals(emptySet(), kinds)
        }
}
