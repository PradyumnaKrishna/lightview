// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.kept.db.KeptDatabase
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.user.db.UserDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.ZoneId
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class LightViewEngineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val grants = RecordingGrants()
    private lateinit var engine: LightViewEngine

    @Before
    fun setUp() {
        FakeDocumentsProvider.reset()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val settingsFile = File(context.cacheDir, "settings-${System.nanoTime()}.preferences_pb")
        engine =
            LightViewEngine(
                database = openCatalog(AndroidSqliteDriver(CatalogDatabase.Schema, context, name = null)),
                kept = openKept(AndroidSqliteDriver(KeptDatabase.Schema, context, name = null)),
                user = openUser(AndroidSqliteDriver(UserDatabase.Schema, context, name = null)),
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
                userJobs = { _, _, _ -> false },
                grants = grants,
            )
    }

    @Test
    fun outageDuringIndexingNeverHidesFiles() =
        runTest {
            FakeDocumentsProvider.put("2024/a.jpg")
            FakeDocumentsProvider.put("2025/b.mp4")
            FakeDocumentsProvider.put("notes.txt")
            engine.addFolder(FakeDocumentsProvider.treeUri)
            engine.indexAll()

            FakeDocumentsProvider.throwingDirs += "${FakeDocumentsProvider.ROOT}/2025"
            engine.indexAll()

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

    @Test
    fun syncAgainReadsAFileFromTheCloudOnceMore() =
        runTest {
            FakeDocumentsProvider.put("2024/a.jpg")
            val sourceId = (engine.addFolder(FakeDocumentsProvider.treeUri) as AddFolderResult.Added).sourceId
            engine.indexAll()
            val item = engine.timeline.inFolder(sourceId, "2024").single()

            engine.problems.syncAgain(listOf(item.id))

            assertEquals(
                1,
                engine
                    .status()
                    .first()
                    .folders
                    .single()
                    .pendingMetadata,
            )
            engine.indexAll(walks = Walks.None)
            assertEquals(
                0,
                engine
                    .status()
                    .first()
                    .folders
                    .single()
                    .pendingMetadata,
            )
        }

    // Listing runs on the schedule or when asked, not every time the app opens.
    @Test
    fun theOpenAppDoesNotWalkFolders() =
        runTest {
            engine.addFolder(FakeDocumentsProvider.treeUri)
            engine.indexAll()
            FakeDocumentsProvider.put("2024/a.jpg")

            engine.indexAll(walks = Walks.None)

            assertEquals(
                0,
                engine
                    .status()
                    .first()
                    .folders
                    .single()
                    .presentFiles,
            )
        }

    @Test
    fun removingAFolderReleasesItsGrant() =
        runTest {
            val id = (engine.addFolder(FakeDocumentsProvider.treeUri) as AddFolderResult.Added).sourceId

            engine.removeFolder(id)

            assertEquals(listOf(FakeDocumentsProvider.treeUri), grants.released)
            assertEquals(emptyList(), engine.status().first().folders)
        }

    @Test
    fun addingAFolderTwiceKeepsOneCopy() =
        runTest {
            val first = engine.addFolder(FakeDocumentsProvider.treeUri) as AddFolderResult.Added

            val second = engine.addFolder(FakeDocumentsProvider.treeUri)

            assertEquals(AddFolderResult.AlreadyAdded(first.sourceId), second)
            assertEquals(
                1,
                engine
                    .status()
                    .first()
                    .folders.size,
            )
        }

    private class RecordingGrants : UriGrants {
        val released = mutableListOf<Uri>()

        override fun persistRead(uri: Uri) = Unit

        override fun release(uri: Uri) {
            released += uri
        }
    }

    // The asset packager unpacks assets named .gz, which left the engine without its place table.
    @Test
    fun theBundledPlaceTableLoadsFromTheAppsAssets() {
        val places = InstrumentationRegistry.getInstrumentation().targetContext.bundledPlaces()

        assertEquals(ZoneId.of("Asia/Kolkata"), places.zoneAt(19.0760, 72.8777))
    }
}
