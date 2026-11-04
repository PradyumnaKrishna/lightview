// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.android.work.IndexWork
import `in`.onpy.lightview.engine.android.work.IndexWorker
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.library.ItemQuery
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.user.db.UserDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What an index pass leaves for the next one: a retry after an outage, and follow-ups that skip recent walks. */
@RunWith(AndroidJUnit4::class)
class IndexWorkTest {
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
                database = openCatalog(AndroidSqliteDriver(CatalogDatabase.Schema, context, name = null)),
                kept = openKept(AndroidSqliteDriver(KeptDatabase.Schema, context, name = null)),
                user = openUser(AndroidSqliteDriver(UserDatabase.Schema, context, name = null)),
                settingsStore =
                    SettingsStore(
                        PreferenceDataStoreFactory.create(
                            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                            produceFile = { File(dir, "settings.preferences_pb") },
                        ),
                    ),
                workManager = WorkManager.getInstance(context),
                // Index now runs through WorkManager here; the test process hosts no engine for jobs.
                userJobs = { _, _, _ -> false },
                sources = { _, _ -> source },
            )
    }

    @Test
    fun aPassCutShortByADroppedConnectionIsRetried() =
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
    fun aFollowUpPassDoesNotWalkAFolderWalkedRecently() =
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
    fun aPassWhileDownloadsArePausedReadsNothingUntilResumed() =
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
        TestListenableWorkerBuilder<IndexWorker>(context)
            .setWorkerFactory(EngineWorkerFactory { engine })
            .build()
            .doWork()
}
