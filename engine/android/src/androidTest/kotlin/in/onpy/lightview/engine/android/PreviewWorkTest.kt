// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.graphics.Bitmap
import android.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.android.work.PreviewWork
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.preview.PreviewFiles
import `in`.onpy.lightview.engine.user.db.UserDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Background master downloads: charging-only asks the OS to wait for charging, and pausing stops them. */
@RunWith(AndroidJUnit4::class)
class PreviewWorkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var engine: LightViewEngine
    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        FakeDocumentsProvider.reset()
        // Workers get this test's engine the way the app's do: through the worker factory.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setWorkerFactory(EngineWorkerFactory { engine }).build(),
        )
        workManager = WorkManager.getInstance(context)
        val dir = File(context.cacheDir, "previews-${System.nanoTime()}")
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
                workManager = workManager,
                // Index now runs through WorkManager here; the test process hosts no engine for jobs.
                userJobs = { _, _, _ -> false },
                grants = NoGrants,
                files = PreviewFiles(File(dir, "masters"), File(dir, "thumbs")),
            )
    }

    // Whether the pass then runs is the OS's decision: WorkManager checks charging against
    // the real battery, which the test driver cannot override for a running worker.
    @Test
    fun backgroundMastersRequireChargingOnlyWhenTheSettingSaysSo() =
        runBlocking {
            FakeDocumentsProvider.put("2025/a.jpg", testPhoto())
            engine.addFolder(FakeDocumentsProvider.treeUri)
            engine.indexAll()
            val chargingOnly = previewPass()

            engine.updateSettings { it.copy(mastersWhileChargingOnly = false) }
            val anyTime = previewPass()

            assertTrue(chargingOnly.constraints.requiresCharging())
            assertFalse(anyTime.constraints.requiresCharging())
            assertEquals(1, pendingMasters())
        }

    @Test
    fun pausingStopsMasterDownloadsUntilResumed() =
        runBlocking {
            FakeDocumentsProvider.put("2025/a.jpg", testPhoto())
            engine.addFolder(FakeDocumentsProvider.treeUri)
            engine.indexAll()

            engine.updateSettings { it.copy(downloadsPaused = true) }
            val whilePaused = previewPasses().filterNot { it.state.isFinished }
            engine.updateSettings { it.copy(downloadsPaused = false) }
            val resumed = previewPass()

            assertEquals(emptyList(), whilePaused)
            assertEquals(WorkInfo.State.ENQUEUED, resumed.state)
            assertEquals(1, pendingMasters())
        }

    @Test
    fun aPassUnderOnlyOpenedPreviewsDownloadsNone() =
        runBlocking {
            FakeDocumentsProvider.put("2025/a.jpg", testPhoto())
            engine.addFolder(FakeDocumentsProvider.treeUri)
            engine.indexAll()
            val opensBefore = FakeDocumentsProvider.openedModes.size

            engine.updateSettings { it.copy(previewScope = PreviewScope.Opened) }
            val pass = engine.fetchMasters(Instant.now().plusSeconds(60))

            assertEquals(0, pass.reports.sumOf { it.kept })
            assertEquals(opensBefore, FakeDocumentsProvider.openedModes.size)
        }

    private fun previewPasses(): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(PreviewWork.PREVIEWS).get()

    /** The one preview pass not finished yet; the unique name may also list cancelled ones, in any order. */
    private fun previewPass(): WorkInfo = previewPasses().single { !it.state.isFinished }

    private suspend fun pendingMasters() =
        engine
            .status()
            .first()
            .folders
            .single()
            .pendingMasters

    /** A small decodable JPEG. */
    private fun testPhoto(): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(230, 120, 30)) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private object NoGrants : UriGrants {
        override fun persistRead(uri: android.net.Uri) = Unit

        override fun release(uri: android.net.Uri) = Unit
    }
}
