// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.catalog.CatalogSchema
import `in`.onpy.lightview.engine.catalog.DerivedSchema
import `in`.onpy.lightview.engine.catalog.KeptSchema
import `in`.onpy.lightview.engine.catalog.UserSchema
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openDerived
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.scan.ScanStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class LightViewEngineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = FakeMediaSource()
    private lateinit var engine: LightViewEngine

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val settingsFile = File(context.cacheDir, "settings-${System.nanoTime()}.preferences_pb")
        engine =
            LightViewEngine(
                database = openCatalog(AndroidSqliteDriver(CatalogSchema, context, name = null)),
                kept = openKept(AndroidSqliteDriver(KeptSchema, context, name = null)),
                user = openUser(AndroidSqliteDriver(UserSchema, context, name = null)),
                derived = openDerived(AndroidSqliteDriver(DerivedSchema, context, name = null)),
                context = context,
                settingsStore =
                    SettingsStore(
                        PreferenceDataStoreFactory.create(
                            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                            produceFile = { settingsFile },
                        ),
                    ),
                workManager = WorkManager.getInstance(context),
                // Index now runs through WorkManager here; the test process hosts no engine for jobs.
                userJobs = { _, _ -> false },
                sources = { _, _ -> source },
            )
        runBlocking { engine.start() }
    }

    @Test
    fun outageDuringIndexingNeverHidesFiles() =
        runTest {
            source.put("2024/a.jpg")
            source.put("2025/b.mp4")
            source.put("notes.txt")
            engine.addFolder("test", "root", "Test")
            walkEveryFolder()

            source.unreadableDirs += "2025"
            walkEveryFolder()

            val folder =
                engine
                    .status()
                    .first()
                    .folders
                    .single()
            assertEquals(2, folder.presentFiles)
            assertEquals(0, folder.missingFiles)
            assertEquals(ScanStatus.Incomplete, folder.lastScan?.status)
        }

    private suspend fun walkEveryFolder() {
        engine.indexNow()
        engine.pipeline.run(Instant.MAX)
    }

    @Test
    fun aRemovedFolderLeavesTheLibrary() =
        runTest {
            val id = (engine.addFolder("test", "root", "Test") as AddFolderResult.Added).sourceId

            engine.folders.remove(id, fromLibrary = false)

            assertEquals(emptyList(), engine.status().first().folders)
        }

    @Test
    fun addingAFolderTwiceKeepsOneCopy() =
        runTest {
            val first = engine.addFolder("test", "root", "Test") as AddFolderResult.Added

            val second = engine.addFolder("test", "root", "Test")

            assertEquals(AddFolderResult.AlreadyAdded(first.sourceId), second)
            assertEquals(
                1,
                engine
                    .status()
                    .first()
                    .folders.size,
            )
        }

    // The asset packager unpacks assets named .gz, which left the engine without its place table.
    @Test
    fun theBundledPlaceTableLoadsFromTheAppsAssets() {
        val places = InstrumentationRegistry.getInstrumentation().targetContext.bundledPlaces()

        assertEquals(ZoneId.of("Asia/Kolkata"), places.zoneAt(19.0760, 72.8777))
    }
}
