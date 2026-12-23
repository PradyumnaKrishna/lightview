// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ModelFetcherTest {
    private val routes = mutableMapOf<String, (HttpExchange) -> Unit>()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                try {
                    routes[ex.requestURI.path]?.invoke(ex) ?: ex.sendResponseHeaders(404, -1)
                } finally {
                    ex.close()
                }
            }
            executor =
                java.util.concurrent.Executors
                    .newCachedThreadPool()
            start()
        }
    private val base = "http://127.0.0.1:${server.address.port}/"
    private val root = Files.createTempDirectory("models").toFile()
    private val catalog = fakeCatalog(base)
    private val models = Models(root, catalog.packs)
    private val people = catalog.packOf(catalog.model(Role.FaceDetector))
    private val photoSearch = catalog.packOf(catalog.model(Role.ImageEncoder))

    private fun fetcher(free: Long = Long.MAX_VALUE, registryUrl: String? = null) =
        ModelFetcher(
            models,
            { free },
            hosts = setOf("127.0.0.1"),
            schemes = setOf("http"),
            floorBytes = 0,
            registryUrl = registryUrl,
        )

    private fun serve(path: String, bytes: ByteArray) {
        routes["/$path"] = { ex ->
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.write(bytes)
        }
    }

    private fun serveAll(pack: ModelPack) = pack.models.forEach { serve(it.file, fakeModelBytes(it.file)) }

    /** [bytes] by ranges as a release host gives them; each answer is cut off after the next of [cutAt]'s bytes. */
    private fun serveRanged(path: String, bytes: ByteArray, cutAt: List<Int> = emptyList()) {
        val cuts = ArrayDeque(cutAt)
        routes["/$path"] = { ex ->
            val range = ex.requestHeaders.getFirst("Range").also { ranges += it }
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            if (range != null) ex.responseHeaders.add("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
            ex.sendResponseHeaders(if (range == null) 200 else 206, (bytes.size - from).toLong())
            ex.responseBody.write(bytes, from, cuts.removeFirstOrNull() ?: (bytes.size - from))
            ex.responseBody.flush()
        }
    }

    private val ranges = mutableListOf<String?>()

    @Test
    fun `a read cut off midway resumes from the bytes already received`() =
        runBlocking<Unit> {
            val file = photoSearch.models.single().file
            serveRanged(file, fakeModelBytes(file), cutAt = listOf(4))

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(photoSearch))

            assertEquals(listOf(null, "bytes=4-"), ranges)
        }

    @Test
    fun `three breaks in a row with nothing received fail`() =
        runBlocking<Unit> {
            val file = photoSearch.models.single().file
            serveRanged(file, fakeModelBytes(file), cutAt = listOf(0, 0, 0))

            assertIs<ModelFetcher.Outcome.Unreachable>(fetcher().fetch(photoSearch))
        }

    @Test
    fun `a host that answers a resumed request with the whole file starts it again`() =
        runBlocking<Unit> {
            val pack = photoSearch
            File(models.staging(pack), pack.models.single().file).writeBytes("XXXX".toByteArray())
            serveAll(pack)

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(pack))
        }

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun `installs a pack and reports its progress`() =
        runBlocking<Unit> {
            val pack = people
            serveAll(pack)
            val seen = mutableListOf<ModelFetcher.Progress>()

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(pack) { seen += it })

            assertIs<Models.State.On>(models.state(people))
            assertEquals(pack.downloadBytes, seen.last().done)
        }

    @Test
    fun `a download that doesn't match its pin installs nothing`() =
        runBlocking<Unit> {
            val pack = photoSearch
            serve(pack.models.single().file, "tampered".toByteArray())

            assertEquals(ModelFetcher.Outcome.HashMismatch, fetcher().fetch(pack))

            assertEquals(Models.State.Off, models.state(photoSearch))
            assertEquals(emptyList(), root.list()!!.toList())
        }

    @Test
    fun `a redirect to a host that isn't pinned is refused`() =
        runBlocking<Unit> {
            val pack = photoSearch
            routes["/${pack.models.single().file}"] = { ex ->
                ex.responseHeaders.add("Location", "http://localhost:${server.address.port}/elsewhere")
                ex.sendResponseHeaders(302, -1)
            }

            assertEquals(ModelFetcher.Outcome.HostRefused("localhost"), fetcher().fetch(pack))
            assertEquals(Models.State.Off, models.state(photoSearch))
        }

    @Test
    fun `a fetch ended partway, as by the process dying, resumes from the bytes on disk`() =
        runBlocking<Unit> {
            val pack = photoSearch
            val bytes = fakeModelBytes(pack.models.single().file)
            val release = CountDownLatch(1)
            routes["/${pack.models.single().file}"] = { ex ->
                val range = ex.requestHeaders.getFirst("Range").also { ranges += it }
                if (range == null) {
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.write(bytes, 0, 4)
                    ex.responseBody.flush()
                    release.await()
                } else {
                    val from = range.removePrefix("bytes=").removeSuffix("-").toInt()
                    ex.responseHeaders.add("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
                    ex.sendResponseHeaders(206, (bytes.size - from).toLong())
                    ex.responseBody.write(bytes, from, bytes.size - from)
                }
            }
            val received = CompletableDeferred<Unit>()
            val first = async(Dispatchers.IO) { fetcher().fetch(pack) { if (it.done == 4L) received.complete(Unit) } }
            received.await()
            first.cancel()
            assertFailsWith<CancellationException> { first.await() }
            release.countDown()

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(pack))

            assertEquals(listOf(null, "bytes=4-"), ranges)
            assertIs<Models.State.On>(models.state(photoSearch))
        }

    @Test
    fun `no space refuses before downloading`() =
        runBlocking<Unit> {
            val pack = photoSearch
            serveAll(pack)

            assertIs<ModelFetcher.Outcome.NoSpace>(fetcher(free = 1).fetch(pack))
            assertEquals(Models.State.Off, models.state(photoSearch))
        }

    @Test
    fun `a fallback mirror is found by the bundled sha256 and verified against the bundled pin`() =
        runBlocking<Unit> {
            val model = photoSearch.models.single()
            val bytes = fakeModelBytes(model.file)
            serve("mirror/${model.file}", bytes)
            val registry =
                """{"version":1,"models":{"image_encoder":{"${model.sha256}":{"bytes":${bytes.size + 1},"urls":["${base}mirror/${model.file}"]}}}}"""
            serve("registry.json", registry.toByteArray())

            assertEquals(
                ModelFetcher.Outcome.Installed,
                fetcher(registryUrl = "${base}registry.json").fetch(photoSearch),
            )
            assertIs<Models.State.On>(models.state(photoSearch))
            assertTrue(models.intact(photoSearch))
        }

    @Test
    fun `a remote hash change cannot redirect a fallback download`() =
        runBlocking<Unit> {
            val model = photoSearch.models.single()
            val updated = "updated-model-weights-from-registry".toByteArray()
            var mirrorRequested = false
            routes["/mirror/${model.file}"] = { ex ->
                mirrorRequested = true
                ex.sendResponseHeaders(200, updated.size.toLong())
                ex.responseBody.write(updated)
            }
            val registry =
                """{"version":1,"models":{"image_encoder":{"${sha256(
                    updated,
                )}":{"bytes":${updated.size},"urls":["${base}mirror/${model.file}"]}}}}"""
            serve("registry.json", registry.toByteArray())

            val outcome = fetcher(registryUrl = "${base}registry.json").fetch(photoSearch)

            assertIs<ModelFetcher.Outcome.Unreachable>(outcome)
            assertFalse(mirrorRequested)
            assertEquals(Models.State.Off, models.state(photoSearch))
        }

    @Test
    fun `a remote registry mirror whose bytes fail the bundled hash is rejected`() =
        runBlocking<Unit> {
            val model = photoSearch.models.single()
            serve("mirror/${model.file}", ByteArray(model.bytes.toInt()) { 9 })
            val registry =
                """{"version":1,"models":{"image_encoder":{"${model.sha256}":{"bytes":${model.bytes},"urls":["${base}mirror/${model.file}"]}}}}"""
            serve("registry.json", registry.toByteArray())

            assertEquals(
                ModelFetcher.Outcome.HashMismatch,
                fetcher(registryUrl = "${base}registry.json").fetch(photoSearch),
            )
            assertEquals(Models.State.Off, models.state(photoSearch))
        }

    @Test
    fun `partial bytes from a failed bundled url are kept to resume from a fallback mirror`() =
        runBlocking<Unit> {
            val model = photoSearch.models.single()
            val bytes = fakeModelBytes(model.file)
            var calls = 0
            routes["/${model.file}"] = { ex ->
                val range = ex.requestHeaders.getFirst("Range")
                if (range == null && calls++ == 0) {
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.write(bytes, 0, PARTIAL)
                    ex.responseBody.flush()
                } else {
                    ex.sendResponseHeaders(404, -1)
                }
            }
            serveRanged("mirror/${model.file}", bytes)
            val registry =
                """{"version":1,"models":{"image_encoder":{"${model.sha256}":{"urls":["${base}mirror/${model.file}"]}}}}"""
            serve("registry.json", registry.toByteArray())

            assertEquals(
                ModelFetcher.Outcome.Installed,
                fetcher(registryUrl = "${base}registry.json").fetch(photoSearch),
            )
            assertEquals("bytes=$PARTIAL-", ranges.last())
            assertIs<Models.State.On>(models.state(photoSearch))
        }

    private companion object {
        const val PARTIAL = 4
    }
}
