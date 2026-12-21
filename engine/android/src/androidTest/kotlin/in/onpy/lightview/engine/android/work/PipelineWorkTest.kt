// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import `in`.onpy.lightview.engine.EngineConfig
import `in`.onpy.lightview.engine.android.EngineWorkerFactory
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.inMemoryDatabases
import `in`.onpy.lightview.engine.android.platform.SettingsStore
import `in`.onpy.lightview.engine.android.work.PipelineWorker
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.SourceError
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
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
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
                schedule = Schedule(context, WorkManager.getInstance(context), userJobs = { _, _ -> false }),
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

            assertEquals(ListenableWorker.Result.retry(), offline)
            assertEquals(ListenableWorker.Result.success(), online)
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

    private suspend fun runPass(): ListenableWorker.Result =
        TestListenableWorkerBuilder<PipelineWorker>(context)
            .setWorkerFactory(EngineWorkerFactory { engine })
            .build()
            .doWork()
}
