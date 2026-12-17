// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class NowActionTest {
    @Test
    fun `check now on mobile data asks for finding new photos before any file is listed`() =
        runBlocking {
            val kinds = NowAction.Check.consentNeeded(metered = true, onMobile = setOf(MobileData.Originals)) { false }

            assertEquals(setOf(MobileData.Indexing), kinds)
        }

    @Test
    fun `nothing is asked off a metered network`() =
        runBlocking {
            val kinds = NowAction.Check.consentNeeded(metered = false, onMobile = emptySet()) { true }

            assertEquals(emptySet(), kinds)
        }
}
