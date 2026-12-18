// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.android.EngineWorkerFactory
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.platform.SettingsStore
import `in`.onpy.lightview.engine.android.work.PipelineWorker
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.data.db.CatalogSchema
import `in`.onpy.lightview.engine.data.db.DerivedSchema
import `in`.onpy.lightview.engine.data.db.KeptSchema
import `in`.onpy.lightview.engine.data.db.UserSchema
import `in`.onpy.lightview.engine.data.db.openCatalog
import `in`.onpy.lightview.engine.data.db.openDerived
import `in`.onpy.lightview.engine.data.db.openKept
import `in`.onpy.lightview.engine.data.db.openUser
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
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
                database = openCatalog(AndroidSqliteDriver(CatalogSchema, context, name = null)),
                kept = openKept(AndroidSqliteDriver(KeptSchema, context, name = null)),
                user = openUser(AndroidSqliteDriver(UserSchema, context, name = null)),
                derived = openDerived(AndroidSqliteDriver(DerivedSchema, context, name = null)),
                settingsStore =
                    SettingsStore(
                        PreferenceDataStoreFactory.create(
                            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                            produceFile = { File(dir, "settings.preferences_pb") },
                        ),
                    ),
                schedule = Schedule(context, WorkManager.getInstance(context), userJobs = { _, _ -> false }),
                sources = { _, _ -> source },
            )
        runBlocking { engine.start() }
    }

    @Test
    fun aRunCutShortByADroppedConnectionIsRetried() =
        runBlocking {
            source.put("2025/a.jpg")
            engine.addFolder("test", "root", "Test")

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
            val folder = (engine.addFolder("test", "root", "Test") as AddFolderResult.Added).sourceId
            runPass()

            source.put("2025/b.jpg")
            runPass()

            // The catalog, not status, which is sampled and may still show the first pass.
            assertEquals(1, engine.library.count(ItemQuery.Folder(folder, "2025")))
        }

    @Test
    fun aRunWhileDownloadsArePausedReadsNothingUntilResumed() =
        runBlocking {
            source.put("2025/a.jpg")
            engine.addFolder("test", "root", "Test")

            engine.updateSettings { it.copy(downloadsPaused = true) }
            runPass()
            val whilePaused = source.opens
            engine.updateSettings { it.copy(downloadsPaused = false) }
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
