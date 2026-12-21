// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import com.sun.net.httpserver.HttpServer
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.comparerAddOn
import `in`.onpy.lightview.engine.models.fakeCatalog
import `in`.onpy.lightview.engine.models.fakeModelBytes
import `in`.onpy.lightview.engine.models.finderAddOn
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.WorkRequests
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelDownloadsTest {
    private val ranges: MutableList<Pair<String, String?>> = Collections.synchronizedList(mutableListOf())
    private val tampered = Collections.synchronizedSet(mutableSetOf<String>())

    @Volatile private var hold: CountDownLatch? = null

    /** A whole file breaks off after [PART] bytes, and ranges fail. */
    @Volatile private var down = false

    private val online = MutableStateFlow(true)

    @Volatile private var mode = PeopleMode.Standard

    @Volatile private var changed: () -> Unit = {}

    @Volatile private var committing: () -> Unit = {}

    // The mode as [mode], with [committing] run as one is written.
    private val prefs =
        object : Preference<SmartPreferences> {
            override val value get() = SmartPreferences(Component.entries.map { it.id }.toSet(), mode)

            override suspend fun update(change: (SmartPreferences) -> SmartPreferences) =
                change(value).also {
                    mode = it.peopleMode
                    committing()
                }
        }

    private val work =
        object : WorkRequests by FakeWorkRequests() {
            override fun ask(stage: StageId) = changed()
        }

    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val file = ex.requestURI.path.removePrefix("/")
                val bytes = if (file in tampered) "tampered".toByteArray() else fakeModelBytes(file)
                val range = ex.requestHeaders.getFirst("Range")
                ranges += file to range
                val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                when {
                    down && range != null -> {
                        ex.sendResponseHeaders(503, -1)
                    }

                    down || hold != null -> {
                        ex.sendResponseHeaders(200, bytes.size.toLong())
                        ex.responseBody.write(bytes, 0, PART)
                        ex.responseBody.flush()
                        hold?.await()
                    }

                    else -> {
                        val served = "bytes $from-${bytes.size - 1}/${bytes.size}"
                        if (from > 0) ex.responseHeaders.add("Content-Range", served)
                        ex.sendResponseHeaders(if (from > 0) 206 else 200, (bytes.size - from).toLong())
                        ex.responseBody.write(bytes, from, bytes.size - from)
                    }
                }
                ex.close()
            }
            executor = Executors.newCachedThreadPool()
            start()
        }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs: MutableList<Job> = Collections.synchronizedList(mutableListOf())
    private val catalog = fakeCatalog("http://127.0.0.1:${server.address.port}/")
    private val comparer = catalog.comparerAddOn
    private val comparerFile = comparer.models.single().file
    private val wantsFile = File(Files.createTempDirectory("wants").toFile(), "model-downloads")
    private val h =
        PipelineHarness(models = Models(Files.createTempDirectory("models").toFile(), catalog)).also {
            it.models.installFake(catalog.packFor(Component.People))
            it.models.installFake(catalog.finderAddOn)
        }

    @AfterTest
    fun stop() {
        hold?.countDown()
        scope.cancel()
        server.stop(0)
    }

    /** A new one stands for a new process: it knows only what the files hold. */
    private fun downloads(): Pair<SmartFeatures, ModelDownloads> {
        val wants = ModelWants(wantsFile)
        val features =
            SmartFeatures(
                h.models,
                ModelFetcher(
                    h.models,
                    { Long.MAX_VALUE },
                    OkHttpClient(),
                    hosts = setOf("127.0.0.1"),
                    schemes = setOf("http"),
                    floorBytes = 0,
                ),
                h.store,
                prefs,
                work,
                { true },
                wants,
            )
        lateinit var downloads: ModelDownloads
        downloads = ModelDownloads(features, wants, { jobs += scope.launch { downloads.run() } }, { online })
        return features to downloads
    }

    private fun SmartFeatures.people() = features.value.first { it.component == Component.People }

    @Test
    fun `Most accurate is committed only once its download matches its pin`() =
        runBlocking<Unit> {
            val (_, downloads) = downloads()
            tampered += comparerFile

            val failed = downloads.setMode(PeopleMode.MostAccurate)

            assertIs<SmartFeatures.ModeChange.Failed>((failed as ModelDownloads.Outcome.Ended).value)
            assertEquals(PeopleMode.Standard, mode)
            assertFalse(h.models.staged(comparer).exists())

            tampered.clear()
            assertEquals(
                ModelDownloads.Outcome.Ended(SmartFeatures.ModeChange.Done),
                downloads.setMode(PeopleMode.MostAccurate),
            )
            assertEquals(PeopleMode.MostAccurate, mode)
        }

    @Test
    fun `a download a dead process left resumes from the bytes on disk, then commits`() =
        runBlocking<Unit> {
            File(h.models.staging(comparer), comparerFile).writeBytes(fakeModelBytes(comparerFile).copyOf(PART))
            ModelWants(wantsFile).add(ModelWant.Mode(PeopleMode.MostAccurate))

            val (features, downloads) = downloads()
            h.models.cleanUp()
            features.tidy()
            downloads.resume()

            withTimeout(WAIT) { while (ModelWants(wantsFile).all().isNotEmpty()) delay(10) }
            assertEquals(listOf(comparerFile to "bytes=$PART-"), ranges.toList())
            assertEquals(PeopleMode.MostAccurate, mode)
        }

    @Test
    fun `a download the network broke off waits for it, then resumes from its bytes`() =
        runBlocking<Unit> {
            down = true
            online.value = false
            val change = async { downloads().second.setMode(PeopleMode.MostAccurate) }
            // Subscribed once the download has broken off and looks at the network.
            withTimeout(WAIT) { online.subscriptionCount.first { it > 0 } }

            down = false
            ranges.clear()
            online.value = true

            assertEquals(ModelDownloads.Outcome.Ended(SmartFeatures.ModeChange.Done), change.await())
            assertEquals(comparerFile to "bytes=$PART-", ranges.first())
        }

    @Test
    fun `the user stopping the app cancels what it was downloading`() =
        runBlocking<Unit> {
            File(h.models.staging(comparer), comparerFile).writeBytes(fakeModelBytes(comparerFile).copyOf(PART))
            ModelWants(wantsFile).add(ModelWant.Mode(PeopleMode.MostAccurate))

            downloads().second.stoppedByUser()

            assertEquals(emptySet(), ModelWants(wantsFile).all())
        }

    @Test
    fun `a job the system stops leaves its download to the job's next run, which resumes it`() =
        runBlocking<Unit> {
            val (_, downloads) = downloads()
            val partial = File(h.models.staged(comparer), comparerFile)
            hold = CountDownLatch(1)

            val change = async { downloads.setMode(PeopleMode.MostAccurate) }
            withTimeout(WAIT) { while (partial.length() < PART) delay(10) }
            withTimeout(WAIT) { jobs.single().cancelAndJoin() }
            assertTrue(change.isActive)

            hold?.countDown()
            hold = null
            downloads.run()

            assertEquals(ModelDownloads.Outcome.Ended(SmartFeatures.ModeChange.Done), change.await())
            assertTrue(comparerFile to "bytes=$PART-" in ranges)
        }

    @Test
    fun `cancelling keeps the mode and removes what the download fetched`() =
        runBlocking<Unit> {
            val (_, downloads) = downloads()
            val partial = File(h.models.staged(comparer), comparerFile)
            hold = CountDownLatch(1)

            val change = async { downloads.setMode(PeopleMode.MostAccurate) }
            withTimeout(10_000) { while (partial.length() < PART) delay(10) }
            downloads.cancel(Component.People)

            assertEquals(ModelDownloads.Outcome.Cancelled, change.await())
            assertEquals(PeopleMode.Standard, mode)
            assertFalse(h.models.staged(comparer).exists())
            assertTrue(ModelWants(wantsFile).all().isEmpty())
        }

    @Test
    fun `a cancel that comes once the pack is in, before the commit, keeps nothing of it`() =
        runBlocking<Unit> {
            val (features, downloads) = downloads()
            changed = {
                changed = {}
                // Its own thread: this one, which the download runs on, waits here.
                thread { runBlocking { downloads.cancel(Component.People) } }
                val until = System.nanoTime() + 10_000_000_000
                while (ModelWants(wantsFile).all().isNotEmpty()) {
                    check(System.nanoTime() < until) { "the cancel never withdrew it" }
                    Thread.sleep(5)
                }
            }

            assertEquals(ModelDownloads.Outcome.Cancelled, downloads.setMode(PeopleMode.MostAccurate))

            assertEquals(PeopleMode.Standard, mode)
            assertEquals(Models.State.Off, h.models.state(comparer))
            assertNull(features.people().modeChange)
        }

    @Test
    fun `a cancel that comes after the commit leaves the caller the truth`() =
        runBlocking<Unit> {
            val (_, downloads) = downloads()
            lateinit var cancelling: Job
            committing = { cancelling = scope.launch { downloads.cancel(Component.People) } }

            val change = downloads.setMode(PeopleMode.MostAccurate)
            cancelling.join()

            assertEquals(ModelDownloads.Outcome.Ended(SmartFeatures.ModeChange.Done), change)
            assertEquals(PeopleMode.MostAccurate, mode)
            assertIs<Models.State.On>(h.models.state(comparer))
        }

    @Test
    fun `a bug in one download ends its caller, and the others still finish`() =
        runBlocking<Unit> {
            ModelWants(wantsFile).add(ModelWant.Turn(Component.PhotoSearch))
            val (_, downloads) = downloads()
            committing = { error("simulated bug") }

            val change = downloads.setMode(PeopleMode.MostAccurate)

            assertIs<ModelDownloads.Outcome.Failed>(change)
            withTimeout(10_000) { while (ModelWants(wantsFile).all().isNotEmpty()) delay(10) }
            assertIs<Models.State.On>(h.models.state(Component.PhotoSearch))
        }

    @Test
    fun `a pack that can't be moved into place ends failed, and its want goes`() =
        runBlocking<Unit> {
            val (_, downloads) = downloads()
            // A file where the pack's folder goes: no rename can put a folder there.
            File(h.models.staged(comparer).parentFile, "${comparer.id}-v${comparer.version}").writeText("")

            assertIs<ModelDownloads.Outcome.Failed>(downloads.setMode(PeopleMode.MostAccurate))
            assertEquals(emptySet(), ModelWants(wantsFile).all())
            assertEquals(PeopleMode.Standard, mode)
        }

    @Test
    fun `a second download of a component is refused while the first is wanted`() =
        runBlocking<Unit> {
            ModelWants(wantsFile).add(ModelWant.Turn(Component.People))

            assertEquals(
                ModelDownloads.Outcome.Ended(SmartFeatures.ModeChange.Busy),
                downloads().second.setMode(PeopleMode.MostAccurate),
            )
        }

    private companion object {
        const val PART = 10

        const val WAIT = 20_000L
    }
}
