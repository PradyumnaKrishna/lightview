// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.EngineConfig
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.diagnostics.RunTrigger
import `in`.onpy.lightview.engine.android.inMemoryDatabases
import `in`.onpy.lightview.engine.android.platform.SettingsStore
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.RunOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class PipelineWorkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = FakeMediaSource()
    private lateinit var engine: LightViewEngine

    @Before
    fun setUp() {
        val dir = File(context.cacheDir, "index-${System.nanoTime()}")
        engine =
            LightViewEngine(
                context = context,
                databases = inMemoryDatabases(context),
                settingsStore =
                    SettingsStore(
                        PreferenceDataStoreFactory.create(
                            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                            produceFile = { File(dir, "settings.preferences_pb") },
                        ),
                    ),
                schedule = NoJobs,
                config = EngineConfig(sources = { _, _ -> source }),
            )
        runBlocking { engine.start() }
    }

    @Test
    fun aRunCutShortByADroppedConnectionIsRetried() =
        runBlocking {
            source.put("2025/a.jpg")
            engine.folders.add("test", "root", "Test")

            source.down = SourceError.Offline
            val offline = runPass()
            source.down = null
            val online = runPass()

            assertTrue(offline.any { it is RunOutcome.Retry }, "$offline")
            assertTrue(online.none { it is RunOutcome.Retry }, "$online")
        }

    @Test
    fun aFollowUpRunDoesNotWalkAFolderWalkedRecently() =
        runBlocking {
            source.put("2025/a.jpg")
            val folder = (engine.folders.add("test", "root", "Test") as AddFolderResult.Added).sourceId
            runPass()

            source.put("2025/b.jpg")
            runPass()

            // The catalog, not status, which is sampled and may still show the first pass.
            assertEquals(1, engine.timeline.days(ItemQuery.Folder(folder, "2025")).sumOf { it.count })
        }

    @Test
    fun aRunWhileDownloadsArePausedReadsNothingUntilResumed() =
        runBlocking {
            source.put("2025/a.jpg")
            engine.folders.add("test", "root", "Test")

            engine.settings.update { it.copy(work = it.work.paused(null)) }
            runPass()
            val whilePaused = source.opens
            engine.settings.update { it.copy(work = it.work.resumed()) }
            runPass()

            assertEquals(0, whilePaused)
            assertTrue(source.opens > 0)
        }

    private suspend fun runPass(): Collection<RunOutcome> {
        val run = JobRun(RunTrigger.Asked, JOB_PASS, Pipeline.Turn.Await)
        val notification = WorkNotification(context)
        try {
            val log = engine.reliability.begin(run.trigger, foreground = false)
            return engine.work.runLogged(run, log, notification).values
        } finally {
            notification.dismiss()
        }
    }
}
