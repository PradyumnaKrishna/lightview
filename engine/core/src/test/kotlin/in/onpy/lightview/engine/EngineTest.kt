// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.library.connections.FakeAuth
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
import `in`.onpy.lightview.engine.library.folders.Encryption
import `in`.onpy.lightview.engine.source.drive.FakeDrive
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.system.settings.FakePrefsStore
import `in`.onpy.lightview.engine.system.settings.OriginalCache
import `in`.onpy.lightview.engine.system.settings.Settings
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.RunOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class EngineTest {
    private val clock = MutableClock()

    @Test
    fun `a Drive folder added is listed, read and shown in the timeline`() =
        runBlocking {
            val drive = Files.createTempDirectory("drive").toFile()
            val root = Files.createTempDirectory("engine").toFile()
            try {
                File(drive, "Photos/2024").mkdirs()
                File(drive, "Photos/2024/a.jpg").writeBytes(jpeg())
                File(drive, "Photos/2024/b.jpg").writeBytes(jpeg())
                File(drive, "Photos/notes.txt").writeText("not media")
                FakeDrive(drive).use { server ->
                    Engine(
                        testPlatform(root, clock, FakeAuth(server.token)),
                        testDatabases(),
                        Activity(clock),
                        EngineConfig(driveApi = server.api),
                    ).use { engine ->
                        engine.start()

                        val added = engine.addDriveFolder(server.id("Photos"), "Photos", Encryption.None)
                        assertIs<AddFolderResult.Added>(added)
                        var runs = 0
                        while (engine.lanes
                                .run(Instant.MAX)
                                .values
                                .any { it is RunOutcome.More }
                        ) {
                            assertTrue(++runs < RUNS, "the lanes still had more after $RUNS runs")
                        }

                        assertEquals(2, engine.library.count(ItemQuery.Timeline))
                    }
                }
            } finally {
                drive.deleteRecursively()
                root.deleteRecursively()
            }
        }

    @Test
    fun `a limit changed during start wins`() =
        runBlocking {
            val root = Files.createTempDirectory("engine").toFile()
            try {
                val cache = RecordingCache()
                Engine(
                    testPlatform(root, clock, system = testSystem(root, originals = cache)),
                    testDatabases(),
                    Activity(clock),
                ).use { engine ->
                    cache.beforeFirst = {
                        runBlocking { engine.settings.update { it.copy(originalCacheBytes = CHANGED) } }
                    }

                    engine.start()

                    assertEquals(CHANGED, withTimeoutOrNull(LIMIT_WAIT) { cache.limit.first { it == CHANGED } })
                }
            } finally {
                root.deleteRecursively()
            }
        }

    @Test
    fun `start brings the schedule in line with the saved settings`() =
        runBlocking {
            val root = Files.createTempDirectory("engine").toFile()
            try {
                val analysisCharging = CompletableDeferred<Boolean>()
                val scheduler =
                    object : IdleScheduler() {
                        override fun analysisChargingChanged(chargingOnly: Boolean) {
                            analysisCharging.complete(chargingOnly)
                        }
                    }
                val saved = FakePrefsStore(EngineSettings(analysisWhileChargingOnly = false))
                Engine(
                    testPlatform(
                        root,
                        clock,
                        system = testSystem(root, saved),
                        work = testWork(scheduler = scheduler),
                    ),
                    testDatabases(),
                    Activity(clock),
                ).use { engine ->
                    engine.start()

                    assertEquals(false, withTimeoutOrNull(LIMIT_WAIT) { analysisCharging.await() })
                }
            } finally {
                root.deleteRecursively()
            }
        }

    @Test
    fun `a pause set during start keeps its resume job`() =
        runBlocking {
            val root = Files.createTempDirectory("engine").toFile()
            try {
                val scheduler = PausedWhileReconciling(clock)
                Engine(
                    testPlatform(root, clock, work = testWork(scheduler = scheduler)),
                    testDatabases(),
                    Activity(clock),
                ).use { engine ->
                    scheduler.settings = engine.settings

                    engine.start()
                    val calls = withTimeoutOrNull(LIMIT_WAIT) { scheduler.resumes.first { it.size == 2 } }

                    assertEquals(listOf("cancel", "resume"), calls)
                }
            } finally {
                root.deleteRecursively()
            }
        }

    @Test
    fun `a closed engine leaves no thread of its own running`() =
        runBlocking {
            val root = Files.createTempDirectory("engine").toFile()
            try {
                val before = Thread.getAllStackTraces().keys
                Engine(testPlatform(root, clock), testDatabases(), Activity(clock)).use { engine ->
                    engine.start()
                    // Analysis runs on a thread of its own, started by its first slice.
                    engine.smartFeatures.stage.slice { false }
                }

                val left = Thread.getAllStackTraces().keys.filter { it !in before && it.name.startsWith("lightview-") }
                left.forEach { it.join(THREAD_WAIT.inWholeMilliseconds) }

                assertEquals(emptyList(), left.filter { it.isAlive }.map { it.name })
            } finally {
                root.deleteRecursively()
            }
        }

    private class RecordingCache : OriginalCache {
        var beforeFirst: () -> Unit = {}
        val limit = MutableStateFlow<Long?>(null)

        override fun cachedBytes(): Long = 0

        override fun clear() = Unit

        override fun limit(bytes: Long) {
            val first = beforeFirst
            beforeFirst = {}
            first()
            limit.value = bytes
        }
    }

    // Pauses from another thread while start reconciles, giving the pause a moment to land first.
    private class PausedWhileReconciling(private val clock: Clock) : IdleScheduler() {
        lateinit var settings: Settings
        val resumes = MutableStateFlow(emptyList<String>())
        private var first = true

        override fun followSettings(onMobile: Set<MobileData>) {
            if (!first) return
            first = false
            val paused = CountDownLatch(1)
            thread {
                val until = clock.instant().plusSeconds(3600)
                runBlocking { settings.update { it.copy(downloadsPaused = true, pausedUntil = until) } }
                paused.countDown()
            }
            paused.await(PAUSE_WAIT.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        }

        override fun resumeAfter(after: Duration) = resumes.update { it + "resume" }

        override fun cancelResume() = resumes.update { it + "cancel" }
    }

    private fun jpeg(): ByteArray =
        ByteArrayOutputStream()
            .also { ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "jpg", it) }
            .toByteArray()

    private companion object {
        const val RUNS = 10
        val LIMIT_WAIT = 5.seconds
        val THREAD_WAIT = 5.seconds
        val PAUSE_WAIT = 300.milliseconds
        const val CHANGED = 123L shl 20
    }
}
