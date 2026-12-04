// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.job.JobScheduler
import android.graphics.Bitmap
import android.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.android.work.AnalysisJobs
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.catalog.CatalogSchema
import `in`.onpy.lightview.engine.catalog.DerivedSchema
import `in`.onpy.lightview.engine.catalog.KeptSchema
import `in`.onpy.lightview.engine.catalog.UserSchema
import `in`.onpy.lightview.engine.catalog.openCatalog
import `in`.onpy.lightview.engine.catalog.openDerived
import `in`.onpy.lightview.engine.catalog.openKept
import `in`.onpy.lightview.engine.catalog.openUser
import `in`.onpy.lightview.engine.ml.Component
import `in`.onpy.lightview.engine.ml.FakeRuntime
import `in`.onpy.lightview.engine.ml.ModelDownloads
import `in`.onpy.lightview.engine.ml.PhoneLoad
import `in`.onpy.lightview.engine.ml.SmartFeatures
import `in`.onpy.lightview.engine.ml.fakeCatalog
import `in`.onpy.lightview.engine.ml.fakeModelBytes
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.RunOutcome
import `in`.onpy.lightview.engine.pipeline.StageId
import `in`.onpy.lightview.engine.pipeline.Wait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
import kotlin.test.assertTrue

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

    private val engine =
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

            engine.pipeline.run(Instant.MAX, systemJob = true)
            assertEquals(Wait.Charger, analysisWait())
            assertEquals(0, runtime.detected)

            // On the charger, a run that is neither a system job nor in front still leaves it to
            // analysis's own job. The phone's state follows the battery broadcast a moment later.
            shell("dumpsys battery set ac 1")
            withTimeout(10_000) {
                while (analysisWait() != Wait.SystemJob) {
                    engine.pipeline.run(Instant.MAX)
                    delay(200)
                }
            }

            val opens = source.opens
            engine.pipeline.run(Instant.MAX, systemJob = true)

            // Both photos, by the first detector and again by the one turning People on installs.
            assertEquals(4, runtime.detected)
            assertEquals(opens, source.opens)
            assertNull(
                engine.pipeline.status.value.stages
                    .firstOrNull { it.id == StageId.Analysis },
            )
        }

    @Test
    fun aRunWithARequiredNotificationLeavesAnalysisToTheAppsOwnRun() =
        runBlocking {
            engine.start()
            engine.smartFeatures.acceptLicence(Component.People)
            engine.smartFeatures.downloads.download(Component.People)
            source.put("a.jpg", photo(Color.RED))
            engine.addFolder("test", "root", "Test")
            shell("dumpsys battery set ac 1")
            withTimeout(10_000) {
                while (analysisWait() != Wait.SystemJob) {
                    engine.pipeline.run(Instant.MAX)
                    delay(200)
                }
            }

            inFront(true)
            try {
                val required = WorkNotification(context).apply { this.required = true }
                val outcome = runInBackground(required)
                assertEquals(Wait.SystemJob, (outcome as RunOutcome.WaitFor).waits[StageId.Analysis])
                assertEquals(0, runtime.detected)

                runInBackground(WorkNotification(context))
                assertTrue(runtime.detected > 0)
            } finally {
                inFront(false)
                AnalysisJobs.JOB_IDS.forEach(context.getSystemService(JobScheduler::class.java)::cancel)
            }
        }

    private suspend fun runInBackground(notification: WorkNotification): RunOutcome =
        try {
            engine.work.runInBackground(
                Instant.MAX,
                engine.reliability.begin(Reliability.Work.Pipeline, RunTrigger.Job, foreground = notification.required),
                notification,
                Pipeline.Turn.Await,
                systemJob = false,
            )
        } finally {
            notification.dismiss()
        }

    private fun inFront(started: Boolean) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            (ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry).currentState =
                if (started) Lifecycle.State.STARTED else Lifecycle.State.CREATED
        }
    }

    private fun analysisWait(): Wait? =
        engine.pipeline.status.value.stages
            .firstOrNull {
                it.id == StageId.Analysis
            }?.waiting

    private fun photo(colour: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
}
