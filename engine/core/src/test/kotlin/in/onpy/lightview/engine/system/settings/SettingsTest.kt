// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.settings

import `in`.onpy.lightview.engine.IdleScheduler
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.testBasics
import `in`.onpy.lightview.engine.work.LaneAsks
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.test.runTest
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SettingsTest {
    @Test
    fun `a read before the engine starts gets the saved settings, not the defaults`() {
        val saved = EngineSettings(WorkPreferences(onMobile = setOf(MobileData.Indexing)))
        val settings = Settings(FakePrefsStore(saved), Today(Clock.systemUTC()), Logger.None, NoEffects)

        assertEquals(saved, settings.value)
    }

    @Test
    fun `a timed pause whose end has passed ends when the settings are reconciled`() =
        runTest {
            val over = EngineSettings(WorkPreferences().paused(Instant.now().minusSeconds(60)))
            val settings = Settings(FakePrefsStore(over), Today(Clock.systemUTC()), Logger.None, NoEffects)

            assertEquals(false, settings.reconcile().work.downloadsPaused)
        }

    @Test
    fun `reconciling a timed pause whose end has passed queues no resume`() =
        runTest {
            val resumes = mutableListOf<Duration>()
            val schedule =
                object : IdleScheduler() {
                    override fun resumeAfter(after: Duration) {
                        resumes += after
                    }
                }
            val effects =
                WorkSettingsEffects(
                    schedule,
                    LaneAsks(schedule, { true }, this),
                    PipelineRequests(File.createTempFile("asks", ".json").apply { deleteOnExit() }),
                    testBasics(Clock.systemUTC()),
                )
            val over = EngineSettings(WorkPreferences().paused(Instant.now().minusSeconds(60)))
            Settings(FakePrefsStore(over), Today(Clock.systemUTC()), Logger.None, effects).reconcile()

            assertEquals(emptyList(), resumes)
        }

    @Test
    fun `a change is kept when its effects fail`() =
        runTest {
            val store = FakePrefsStore()
            val log = Errors()
            val settings = Settings(store, Today(Clock.systemUTC()), log, Failing())

            val changed = settings.update { it.copy(groupByDate = !it.groupByDate) }

            assertEquals(changed to changed, store.load() to settings.value)
            assertEquals(1, log.errors.size)
        }

    @Test
    fun `effects that failed are reconciled from the settings kept`() =
        runTest {
            val effects = Failing()
            val settings = Settings(FakePrefsStore(), Today(Clock.systemUTC()), Logger.None, effects)

            val changed =
                settings.update {
                    it.copy(work = it.work.copy(analysisWhileChargingOnly = !it.work.analysisWhileChargingOnly))
                }

            assertEquals(listOf(changed), effects.reconciled)
        }

    @Test
    fun `a write from a change's own effects fails instead of waiting forever`() =
        runTest {
            val log = Errors()
            lateinit var settings: Settings
            settings =
                Settings(
                    FakePrefsStore(),
                    Today(Clock.systemUTC()),
                    log,
                    object : SettingsEffects {
                        override suspend fun changed(before: EngineSettings, after: EngineSettings) {
                            settings.pause()
                        }

                        override suspend fun reconcile(current: EngineSettings) = Unit
                    },
                )

            settings.resume()

            assertIs<IllegalStateException>(log.errors.single())
        }

    private class Failing : SettingsEffects {
        val reconciled = mutableListOf<EngineSettings>()

        override suspend fun changed(before: EngineSettings, after: EngineSettings) = error("effect failed")

        override suspend fun reconcile(current: EngineSettings) {
            reconciled += current
        }
    }

    private class Errors : Logger {
        val errors = mutableListOf<Throwable>()

        override fun debug(message: String) = Unit

        override fun info(message: String) = Unit

        override fun warn(message: String) = Unit

        override fun error(message: String, error: Throwable) {
            errors += error
        }
    }
}
