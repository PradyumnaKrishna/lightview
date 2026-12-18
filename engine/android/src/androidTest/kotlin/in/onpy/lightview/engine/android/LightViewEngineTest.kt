// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.android.platform.SettingsStore
import `in`.onpy.lightview.engine.android.platform.bundledPlaces
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.data.db.CatalogSchema
import `in`.onpy.lightview.engine.data.db.DerivedSchema
import `in`.onpy.lightview.engine.data.db.KeptSchema
import `in`.onpy.lightview.engine.data.db.UserSchema
import `in`.onpy.lightview.engine.data.db.openCatalog
import `in`.onpy.lightview.engine.data.db.openDerived
import `in`.onpy.lightview.engine.data.db.openKept
import `in`.onpy.lightview.engine.data.db.openUser
import `in`.onpy.lightview.engine.library.scan.ScanStatus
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
                schedule = Schedule(context, WorkManager.getInstance(context), userJobs = { _, _ -> false }),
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
        engine.lanes.run(Instant.MAX)
    }

    // The asset packager unpacks assets named .gz, which left the engine without its place table.
    @Test
    fun theBundledPlaceTableLoadsFromTheAppsAssets() {
        val places = InstrumentationRegistry.getInstrumentation().targetContext.bundledPlaces()

        assertEquals(ZoneId.of("Asia/Kolkata"), places.zoneAt(19.0760, 72.8777))
    }
}
