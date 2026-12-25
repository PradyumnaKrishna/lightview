// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import com.sun.net.httpserver.HttpServer
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.fakeModelBytes
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.WorkRequests
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ModelDownloadsTest {
    private val ranges: MutableList<Pair<String, String?>> = Collections.synchronizedList(mutableListOf())
    private val tampered = Collections.synchronizedSet(mutableSetOf<String>())

    @Volatile private var hold: CountDownLatch? = null

    /** A whole file breaks off after [PART] bytes, and ranges fail. */
    @Volatile private var down = false

    private val online = MutableStateFlow(true)

    /** Once a download has read that the phone is offline. */
    private val sawOffline = CompletableDeferred<Unit>()

    @Volatile private var changed: () -> Unit = {}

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
    private val plans = fakePlans("http://127.0.0.1:${server.address.port}/")
    private val peoplePack = plans.packFor(Component.People)
    private val firstFile = peoplePack.downloads.first().file
    private val wantsFile = File(Files.createTempDirectory("wants").toFile(), "model-downloads")
    private val h = PipelineHarness(plans = plans)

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
                h.plans,
                ModelFetcher(
                    h.models,
                    { Long.MAX_VALUE },
                    hosts = setOf("127.0.0.1"),
                    schemes = setOf("http"),
                    floorBytes = 0,
                    registryUrl = null,
                ),
                h.store,
                work,
                wants,
            )
        lateinit var downloads: ModelDownloads
        downloads =
            ModelDownloads(features, wants, { jobs += scope.launch { downloads.run() } }, {
                online.onEach { if (!it) sawOffline.complete(Unit) }
            })
        return features to downloads
    }

    @Test
    fun `a component installs only once its download matches its pin`() =
        runBlocking<Unit> {
            val (_, downloads) = downloads()
            tampered += firstFile

            val failed = downloads.download(Component.People)

            assertIs<SmartFeatures.Download.Failed>((failed as ModelDownloads.Outcome.Ended).value)
            assertEquals(Models.State.Off, h.models.state(peoplePack))
            assertFalse(h.models.staged(peoplePack).exists())

            tampered.clear()
            assertEquals(
                ModelDownloads.Outcome.Ended(SmartFeatures.Download.Installed),
                downloads.download(Component.People),
            )
            assertIs<Models.State.On>(h.models.state(peoplePack))
        }

    @Test
    fun `a download a dead process left resumes from the bytes on disk, then installs`() =
        runBlocking<Unit> {
            File(h.models.staging(peoplePack), firstFile).writeBytes(fakeModelBytes(firstFile).copyOf(PART))
            ModelWants(wantsFile).add(Component.People)

            val (features, downloads) = downloads()
            h.models.cleanUp()
            features.tidy()
            downloads.resume()

            withTimeout(WAIT) { while (ModelWants(wantsFile).all().isNotEmpty()) delay(10) }
            assertEquals(firstFile to "bytes=$PART-", ranges.first())
            assertIs<Models.State.On>(h.models.state(peoplePack))
        }

    @Test
    fun `a download the network broke off waits for it, then resumes from its bytes`() =
        runBlocking<Unit> {
            down = true
            online.value = false
            val job = async { downloads().second.download(Component.People) }
            // The download broke off and looked at the network: from here on it waits for it.
            withTimeout(WAIT) { sawOffline.await() }

            down = false
            ranges.clear()
            online.value = true

            assertEquals(ModelDownloads.Outcome.Ended(SmartFeatures.Download.Installed), job.await())
            assertEquals(firstFile to "bytes=$PART-", ranges.first())
        }

    @Test
    fun `the user stopping the app cancels what it was downloading`() =
        runBlocking<Unit> {
            File(h.models.staging(peoplePack), firstFile).writeBytes(fakeModelBytes(firstFile).copyOf(PART))
            ModelWants(wantsFile).add(Component.People)

            downloads().second.stoppedByUser()

            assertEquals(emptySet(), ModelWants(wantsFile).all())
        }

    @Test
    fun `a job the system stops leaves its download to the job's next run, which resumes it`() =
        runBlocking<Unit> {
            val (_, downloads) = downloads()
            val partial = File(h.models.staged(peoplePack), firstFile)
            hold = CountDownLatch(1)

            val job = async { downloads.download(Component.People) }
            withTimeout(WAIT) { while (partial.length() < PART) delay(10) }
            withTimeout(WAIT) { jobs.single().cancelAndJoin() }
            assertTrue(job.isActive)

            hold?.countDown()
            hold = null
            downloads.run()

            assertEquals(ModelDownloads.Outcome.Ended(SmartFeatures.Download.Installed), job.await())
            assertTrue(firstFile to "bytes=$PART-" in ranges)
        }

    @Test
    fun `cancelling removes what the download fetched`() =
        runBlocking<Unit> {
            val (_, downloads) = downloads()
            val partial = File(h.models.staged(peoplePack), firstFile)
            hold = CountDownLatch(1)

            val job = async { downloads.download(Component.People) }
            withTimeout(10_000) { while (partial.length() < PART) delay(10) }
            downloads.cancel(Component.People)

            assertEquals(ModelDownloads.Outcome.Cancelled, job.await())
            assertEquals(Models.State.Off, h.models.state(peoplePack))
            assertFalse(h.models.staged(peoplePack).exists())
            assertTrue(ModelWants(wantsFile).all().isEmpty())
        }

    @Test
    fun `a bug in one download ends its caller, and the others still finish`() =
        runBlocking<Unit> {
            ModelWants(wantsFile).add(Component.PhotoSearch)
            val (_, downloads) = downloads()
            // A file where People's pack folder goes: installing throws, PhotoSearch still installs.
            File(h.models.staged(peoplePack).parentFile, "${peoplePack.id}-v${peoplePack.version}").writeText("")

            val outcome = downloads.download(Component.People)

            assertIs<ModelDownloads.Outcome.Failed>(outcome)
            withTimeout(10_000) { while (ModelWants(wantsFile).all().isNotEmpty()) delay(10) }
            assertIs<Models.State.On>(h.models.state(plans.packFor(Component.PhotoSearch)))
        }

    @Test
    fun `a pack that can't be moved into place ends failed, and its want goes`() =
        runBlocking<Unit> {
            val (_, downloads) = downloads()
            // A file where the pack's folder goes: no rename can put a folder there.
            File(h.models.staged(peoplePack).parentFile, "${peoplePack.id}-v${peoplePack.version}").writeText("")

            assertIs<ModelDownloads.Outcome.Failed>(downloads.download(Component.People))
            assertEquals(emptySet(), ModelWants(wantsFile).all())
        }

    private companion object {
        const val PART = 10

        const val WAIT = 20_000L
    }
}
