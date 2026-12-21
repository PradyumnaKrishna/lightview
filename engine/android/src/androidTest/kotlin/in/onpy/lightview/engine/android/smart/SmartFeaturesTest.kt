// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.smart

import android.graphics.Bitmap
import android.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import `in`.onpy.lightview.engine.EngineConfig
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.inMemoryDatabases
import `in`.onpy.lightview.engine.android.newAppScope
import `in`.onpy.lightview.engine.android.platform.SettingsStore
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.fakeModelBytes
import `in`.onpy.lightview.engine.smart.ModelDownloads
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.analysis.ModelSource
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.work.Lane
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
    private val plans = fakePlans("http://127.0.0.1:${server.localPort}/")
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

    private val jobScope = newAppScope()

    private val engine: LightViewEngine =
        run {
            WorkManagerTestInitHelper.initializeTestWorkManager(context)
            val noBackup = Files.createTempDirectory(context.cacheDir.toPath(), "engine").toFile()
            LightViewEngine(
                databases = inMemoryDatabases(context),
                context = context,
                settingsStore =
                    SettingsStore(
                        PreferenceDataStoreFactory.create(
                            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                            produceFile = { File(noBackup, "settings.preferences_pb") },
                        ),
                    ),
                schedule = Schedule(context, WorkManager.getInstance(context), userJobs = { _, _ -> false }),
                config =
                    EngineConfig(
                        models = ModelSource(plans, hosts = setOf("127.0.0.1"), schemes = setOf("http")),
                        sources = { _, _ -> source },
                    ),
                smart =
                    SmartOverrides(
                        runtimes = { runtime },
                        load = PhoneLoad.Idle,
                        // In this process: the test's application hosts no engine for a job to reach.
                        jobs = {
                            jobScope.launch {
                                this@SmartFeaturesTest
                                    .engine.smartFeatures.downloads
                                    .run()
                            }
                        },
                    ),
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
        jobScope.cancel()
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
            engine.folders.add("test", "root", "Test")
            // Masters on battery whatever the default, so the first wait can only be analysis's own.
            engine.settings.update { it.copy(work = it.work.copy(mastersWhileChargingOnly = false)) }

            engine.lanes.run(Instant.MAX, systemJob = true)
            assertEquals(Wait.Charger, analysisWait())
            assertEquals(0, runtime.detected)

            // On the charger, a run that is not a system job still leaves it to analysis's own job.
            // The phone's state follows the battery broadcast a moment later.
            shell("dumpsys battery set ac 1")
            withTimeout(10_000) {
                while (analysisWait() != Wait.SystemJob) {
                    media.run(Instant.MAX)
                    delay(200)
                }
            }

            val opens = source.opens
            media.run(Instant.MAX, systemJob = true)

            // Both photos, by the first detector and again by the one turning People on installs.
            assertEquals(4, runtime.detected)
            assertEquals(opens, source.opens)
            assertNull(analysis())
        }

    // The pipeline's own status, set as it runs; the lanes' follows it a moment later.
    private val media get() = engine.lanes.pipelines.getValue(Lane.Media)

    private fun analysis() =
        media.status.value.stages
            .firstOrNull { it.id == StageId.Analysis }

    private fun analysisWait(): Wait? = analysis()?.waiting

    private fun photo(colour: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
}
