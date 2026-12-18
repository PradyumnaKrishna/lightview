// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.settings

import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.source.budget.DailyLimit
import `in`.onpy.lightview.engine.testKept
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals

class PreviewEstimatesTest {
    @Test
    fun `estimates asked for before the engine starts follow the saved daily limit`() =
        runTest {
            val saved = FakePrefsStore(EngineSettings(dailyLimit = DailyLimit.NotSet))
            val settings = Settings(saved, Today(Clock.systemUTC()), Logger.None, NoEffects)

            val estimates =
                PreviewEstimates(
                    TestCatalog().db,
                    testKept(),
                    settings,
                    StandardTestDispatcher(testScheduler),
                ).all()

            assertEquals(listOf(null), estimates.map { it.days }.distinct())
        }
}
