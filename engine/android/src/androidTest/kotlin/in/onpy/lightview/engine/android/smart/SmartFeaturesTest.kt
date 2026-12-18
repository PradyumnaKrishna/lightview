// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.smart

import android.graphics.Bitmap
import android.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.platform.SettingsStore
import `in`.onpy.lightview.engine.android.processScope
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.data.db.CatalogSchema
import `in`.onpy.lightview.engine.data.db.DerivedSchema
import `in`.onpy.lightview.engine.data.db.KeptSchema
import `in`.onpy.lightview.engine.data.db.UserSchema
import `in`.onpy.lightview.engine.data.db.openCatalog
import `in`.onpy.lightview.engine.data.db.openDerived
import `in`.onpy.lightview.engine.data.db.openKept
import `in`.onpy.lightview.engine.data.db.openUser
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.ModelDownloads
import `in`.onpy.lightview.engine.models.fakeCatalog
import `in`.onpy.lightview.engine.models.fakeModelBytes
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.time.Instant
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(AndroidJUnit4::class)
class SmartFeaturesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = FakeMediaSource()
    private val server = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
    private val catalog = fakeCatalog("http://127.0.0.1:${server.localPort}/")
    private val runtime = FakeRuntime()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    val path =
                        it
                            .getInputStream()
                            .bufferedReader()
                            .readLine()
                            .split(' ')[1]
                    val body = fakeModelBytes(path.removePrefix("/"))
                    val out = it.getOutputStream()
                    out.write(
                        "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray(),
                    )
                    out.write(body)
                    out.flush()
                }
            }
        }
    }

    private val engine: LightViewEngine =
        run {
            WorkManagerTestInitHelper.initializeTestWorkManager(context)
            val noBackup = Files.createTempDirectory(context.cacheDir.toPath(), "engine").toFile()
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
                            produceFile = { File(noBackup, "settings.preferences_pb") },
                        ),
                    ),
                schedule = Schedule(context, WorkManager.getInstance(context), userJobs = { _, _ -> false }),
                sources = { _, _ -> source },
                modelCatalog = catalog,
                modelHosts = setOf("127.0.0.1"),
                modelSchemes = setOf("http"),
                modelRuntime = runtime,
                phone = PhoneLoad.Idle,
                // In this process: the test's application hosts no engine for a job to reach.
                modelJobs = {
                    processScope.launch {
                        this@SmartFeaturesTest
                            .engine.smartFeatures.downloads
                            .run()
                    }
                },
            )
        }

    private fun shell(command: String) {
        InstrumentationRegistry
            .getInstrumentation()
            .uiAutomation
            .executeShellCommand(command)
            .close()
    }

    @After
    fun stop() {
        server.close()
        shell("dumpsys battery reset")
    }

    @Test
    fun aDownloadedComponentAnalysesKeptPreviewsOnlyInAScheduledRun() =
        runBlocking {
            engine.start()
            shell("dumpsys battery unplug")
            engine.smartFeatures.acceptLicence(Component.People)
            assertEquals(
                ModelDownloads.Outcome.Ended(SmartFeatures.Download.Installed),
                engine.smartFeatures.downloads.download(Component.People),
            )
            source.put("a.jpg", photo(Color.RED))
            source.put("b.jpg", photo(Color.BLUE))
            engine.addFolder("test", "root", "Test")

            engine.lanes.run(Instant.MAX, systemJob = true)
            assertEquals(Wait.Charger, analysisWait())
            assertEquals(0, runtime.detected)

            // On the charger, a run that is not a system job still leaves it to analysis's own job.
            // The phone's state follows the battery broadcast a moment later.
            shell("dumpsys battery set ac 1")
            withTimeout(10_000) {
                while (analysisWait() != Wait.SystemJob) {
                    engine.lanes.run(Instant.MAX)
                    delay(200)
                }
            }

            val opens = source.opens
            engine.lanes.run(Instant.MAX, systemJob = true)

            // Both photos, by the first detector and again by the one turning People on installs.
            assertEquals(4, runtime.detected)
            assertEquals(opens, source.opens)
            assertNull(
                engine.lanes.status.value.stages
                    .firstOrNull { it.id == StageId.Analysis },
            )
        }

    private fun analysisWait(): Wait? =
        engine.lanes.status.value.stages
            .firstOrNull {
                it.id == StageId.Analysis
            }?.waiting

    private fun photo(colour: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
}
