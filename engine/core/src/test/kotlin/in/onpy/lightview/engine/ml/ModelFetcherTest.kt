// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ModelFetcherTest {
    private val routes = mutableMapOf<String, (HttpExchange) -> Unit>()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                routes[ex.requestURI.path]?.invoke(ex) ?: ex.sendResponseHeaders(404, -1)
                ex.close()
            }
            executor =
                java.util.concurrent.Executors
                    .newCachedThreadPool()
            start()
        }
    private val base = "http://127.0.0.1:${server.address.port}/"
    private val root = Files.createTempDirectory("models").toFile()
    private val catalog = fakeCatalog(base)
    private val models = Models(root, catalog)

    private fun fetcher(free: Long = Long.MAX_VALUE) =
        ModelFetcher(
            models,
            { free },
            OkHttpClient(),
            hosts = setOf("127.0.0.1"),
            schemes = setOf("http"),
            floorBytes = 0,
        )

    private fun serve(path: String, bytes: ByteArray) {
        routes["/$path"] = { ex ->
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.write(bytes)
        }
    }

    private fun serveAll(pack: ModelPack) = pack.models.forEach { serve(it.file, fakeModelBytes(it.file)) }

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun `installs a pack and reports its progress`() =
        runBlocking<Unit> {
            val pack = catalog.packFor(Component.People)
            serveAll(pack)
            val seen = mutableListOf<ModelFetcher.Progress>()

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(pack) { seen += it })

            assertIs<Models.State.On>(models.state(Component.People))
            assertEquals(pack.downloadBytes, seen.last().done)
        }

    @Test
    fun `takes model files out of a zip`() =
        runBlocking<Unit> {
            val files = listOf("det_500m.onnx", "w600k_mbf.onnx")
            val zip =
                ByteArrayOutputStream()
                    .also { out ->
                        ZipOutputStream(out).use { z ->
                            files.forEach { name ->
                                z.putNextEntry(ZipEntry("buffalo_sc/$name"))
                                z.write(fakeModelBytes(name))
                            }
                        }
                    }.toByteArray()
            serve("buffalo_sc.zip", zip)
            val fake = catalog.packFor(Component.People)
            val pack =
                fake.copy(
                    downloads =
                        listOf(
                            ModelPack.Download.Zip(base + "buffalo_sc.zip", sha256(zip), zip.size.toLong(), files),
                        ),
                )

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(pack))
            assertIs<Models.State.On>(Models(root, ModelCatalog(listOf(pack))).state(Component.People))
        }

    @Test
    fun `a download that doesn't match its pin installs nothing`() =
        runBlocking<Unit> {
            val pack = catalog.packFor(Component.PhotoSearch)
            serve(pack.models.single().file, "tampered".toByteArray())

            assertEquals(ModelFetcher.Outcome.HashMismatch, fetcher().fetch(pack))

            assertEquals(Models.State.Off, models.state(Component.PhotoSearch))
            assertEquals(emptyList(), root.list()!!.toList())
        }

    @Test
    fun `a redirect to a host that isn't pinned is refused`() =
        runBlocking<Unit> {
            val pack = catalog.packFor(Component.PhotoSearch)
            routes["/${pack.models.single().file}"] = { ex ->
                ex.responseHeaders.add("Location", "http://localhost:${server.address.port}/elsewhere")
                ex.sendResponseHeaders(302, -1)
            }

            assertEquals(ModelFetcher.Outcome.HostRefused("localhost"), fetcher().fetch(pack))
            assertEquals(Models.State.Off, models.state(Component.PhotoSearch))
        }

    @Test
    fun `cancelling leaves nothing behind`() =
        runBlocking<Unit> {
            val pack = catalog.packFor(Component.PhotoSearch)
            val release = CountDownLatch(1)
            routes["/${pack.models.single().file}"] = { ex ->
                ex.sendResponseHeaders(200, pack.downloadBytes)
                ex.responseBody.write(fakeModelBytes(pack.models.single().file).copyOf(4))
                ex.responseBody.flush()
                release.await()
            }
            val started = CompletableDeferred<Unit>()
            val fetch = async(Dispatchers.IO) { fetcher().fetch(pack) { started.complete(Unit) } }

            started.await()
            fetch.cancel()
            assertFailsWith<CancellationException> { fetch.await() }
            release.countDown()

            assertEquals(Models.State.Off, models.state(Component.PhotoSearch))
            assertTrue(root.walk().none { it.isFile })
        }

    @Test
    fun `no space refuses before downloading`() =
        runBlocking<Unit> {
            val pack = catalog.packFor(Component.PhotoSearch)
            serveAll(pack)

            assertIs<ModelFetcher.Outcome.NoSpace>(fetcher(free = 1).fetch(pack))
            assertEquals(Models.State.Off, models.state(Component.PhotoSearch))
        }
}
