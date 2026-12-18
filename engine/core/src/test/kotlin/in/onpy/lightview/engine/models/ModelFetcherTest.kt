// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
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

    /**
     * [zip] answered by ranges, behind a redirect to a signed URL as a release's is; [served] counts
     * the bytes sent and [asked] the ranges. The nth signed URL answers 403 after [expiresAfter] (n)
     * ranges; the first ranges longer than a local header and short of the archive's end (the entry's
     * bytes) are cut off after [cutAt]'s bytes, one each.
     */
    private fun serveRanged(
        path: String,
        zip: ByteArray,
        ranged: Boolean = true,
        expiresAfter: (Int) -> Int = { Int.MAX_VALUE },
        cutAt: List<Int> = emptyList(),
    ) {
        var signatures = 0
        val cuts = ArrayDeque(cutAt)
        routes["/$path"] = { ex ->
            val signature = ++signatures
            var answered = 0
            routes["/signed/$signature/$path"] = signed@{ ex ->
                if (++answered > expiresAfter(signature)) return@signed ex.sendResponseHeaders(403, -1)
                val range =
                    ex.requestHeaders
                        .getFirst("Range")
                        ?.removePrefix("bytes=")
                        ?.split('-')
                if (range == null || !ranged) {
                    ex.sendResponseHeaders(200, zip.size.toLong())
                    ex.responseBody.write(zip)
                    served += zip.size
                    return@signed
                }
                val (from, to) = range.map { it.toInt() }
                val end = minOf(to, zip.size - 1)
                asked += from.toLong()..end.toLong()
                ex.responseHeaders.add("Content-Range", "bytes $from-$end/${zip.size}")
                ex.sendResponseHeaders(206, (end - from + 1).toLong())
                val entry = end - from + 1 > 30 && end < zip.size - 1
                val sent = if (entry) cuts.removeFirstOrNull() ?: (end - from + 1) else end - from + 1
                ex.responseBody.write(zip, from, sent)
                ex.responseBody.flush()
                served += sent
            }
            ex.responseHeaders.add("Location", "${base}signed/$signature/$path")
            ex.sendResponseHeaders(302, -1)
        }
    }

    private val asked = mutableListOf<LongRange>()

    private var served = 0L

    /** A release zip with a large entry that is not wanted, and [entry] holding [content]. */
    private fun releaseZip(entry: String, content: ByteArray): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                ZipOutputStream(out).use { z ->
                    z.putNextEntry(ZipEntry("decoy.onnx"))
                    z.write(java.util.Random(1).let { r -> ByteArray(300_000).also(r::nextBytes) })
                    z.putNextEntry(ZipEntry(entry))
                    z.write(content)
                }
            }.toByteArray()

    private fun entryPack(entry: String, zip: ByteArray, content: ByteArray? = null): ModelPack {
        val fake = catalog.packFor(Component.PhotoSearch)
        val model =
            fake.models.single().let {
                if (content == null) it else it.copy(sha256 = sha256(content), bytes = content.size.toLong())
            }
        val whole = ModelPack.Download.Zip(base + "release.zip", sha256(zip), zip.size.toLong(), listOf(model.file))
        val stored =
            java.util.zip.ZipFile(Files.createTempFile("release", ".zip").toFile().apply { writeBytes(zip) }).use {
                it.getEntry(entry).compressedSize
            }
        return fake.copy(
            downloads = listOf(ModelPack.Download.ZipEntry(entry, model.sha256, model.bytes, whole, stored)),
            models = listOf(model),
        )
    }

    @Test
    fun `one entry of a zip installs by ranges, without the rest of the archive`() =
        runBlocking<Unit> {
            val pack = catalog.packFor(Component.PhotoSearch)
            val zip = releaseZip("dir/${pack.models.single().file}", fakeModelBytes(pack.models.single().file))
            serveRanged("release.zip", zip)

            assertEquals(
                ModelFetcher.Outcome.Installed,
                fetcher().fetch(entryPack("dir/${pack.models.single().file}", zip)),
            )

            assertIs<Models.State.On>(models.state(Component.PhotoSearch))
            assertTrue(served < zip.size / 2, "fetched $served of ${zip.size} bytes")
        }

    @Test
    fun `an entry whose bytes aren't the pinned ones installs nothing`() =
        runBlocking<Unit> {
            val pack = catalog.packFor(Component.PhotoSearch)
            val file = pack.models.single().file
            val zip = releaseZip(file, "tampered".toByteArray())
            serveRanged("release.zip", zip)

            assertEquals(ModelFetcher.Outcome.HashMismatch, fetcher().fetch(entryPack(file, zip)))

            assertEquals(Models.State.Off, models.state(Component.PhotoSearch))
            assertEquals(emptyList(), root.list()!!.toList())
        }

    @Test
    fun `a read cut off mid-entry resumes from the bytes already received`() =
        runBlocking<Unit> {
            val file =
                catalog
                    .packFor(Component.PhotoSearch)
                    .models
                    .single()
                    .file
            val content = java.util.Random(2).let { r -> ByteArray(200_000).also(r::nextBytes) }
            val zip = releaseZip(file, content)
            serveRanged("release.zip", zip, cutAt = listOf(50_000))

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(entryPack(file, zip, content)))

            val (cut, resumed) = asked.filter { it.last == asked.last().last }
            assertEquals(cut.first + 50_000, resumed.first)
        }

    @Test
    fun `a zip entry resumes from its bytes on disk in a later fetch`() =
        runBlocking<Unit> {
            val file =
                catalog
                    .packFor(Component.PhotoSearch)
                    .models
                    .single()
                    .file
            val content = java.util.Random(3).let { r -> ByteArray(200_000).also(r::nextBytes) }
            val zip = releaseZip(file, content)
            val pack = entryPack(file, zip, content)
            serveRanged("release.zip", zip, cutAt = listOf(50_000, 0, 0, 0))
            assertIs<ModelFetcher.Outcome.Unreachable>(fetcher().fetch(pack))
            val entryEnd =
                asked
                    .groupBy { it.last }
                    .filterValues { it.size > 1 }
                    .keys
                    .single()
            val entryStart = asked.first { it.last == entryEnd }.first

            asked.clear()
            serveRanged("release.zip", zip)

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(pack))
            assertEquals(entryStart + 50_000, asked.single { it.last == entryEnd }.first)
        }

    @Test
    fun `a host that answers a resumed request with the whole file starts it again`() =
        runBlocking<Unit> {
            val pack = catalog.packFor(Component.PhotoSearch)
            File(models.staging(pack), pack.models.single().file).writeBytes("XXXX".toByteArray())
            serveAll(pack)

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(pack))
        }

    @Test
    fun `a signed URL that expires mid-download is resolved again, each time it expires`() =
        runBlocking<Unit> {
            val file =
                catalog
                    .packFor(Component.PhotoSearch)
                    .models
                    .single()
                    .file
            val zip = releaseZip(file, fakeModelBytes(file))
            // Each URL serves its probe and one range: the header and the entry each meet an expiry.
            serveRanged("release.zip", zip, expiresAfter = { 2 })

            assertEquals(ModelFetcher.Outcome.Installed, fetcher().fetch(entryPack(file, zip)))
        }

    @Test
    fun `a 403 straight after resolving again fails rather than resolving forever`() =
        runBlocking<Unit> {
            val file =
                catalog
                    .packFor(Component.PhotoSearch)
                    .models
                    .single()
                    .file
            val zip = releaseZip(file, fakeModelBytes(file))
            serveRanged("release.zip", zip, expiresAfter = { if (it == 1) 2 else 1 })

            assertIs<ModelFetcher.Outcome.Unreachable>(fetcher().fetch(entryPack(file, zip)))
        }

    @Test
    fun `three breaks in a row with nothing received fail`() =
        runBlocking<Unit> {
            val file =
                catalog
                    .packFor(Component.PhotoSearch)
                    .models
                    .single()
                    .file
            val zip = releaseZip(file, fakeModelBytes(file))
            serveRanged("release.zip", zip, cutAt = listOf(0, 0, 0))

            assertIs<ModelFetcher.Outcome.Unreachable>(fetcher().fetch(entryPack(file, zip)))
        }

    @Test
    fun `a server that ignores ranges fails rather than sending the whole archive`() =
        runBlocking<Unit> {
            val file =
                catalog
                    .packFor(Component.PhotoSearch)
                    .models
                    .single()
                    .file
            val zip = releaseZip(file, fakeModelBytes(file))
            serveRanged("release.zip", zip, ranged = false)

            assertIs<ModelFetcher.Outcome.Unreachable>(fetcher().fetch(entryPack(file, zip)))

            assertEquals(Models.State.Off, models.state(Component.PhotoSearch))
        }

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
            assertIs<Models.State.On>(Models(root, ModelCatalog(listOf(pack), emptyList())).state(pack))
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
    fun `a fetch ended partway, as by the process dying, resumes from the bytes on disk`() =
        runBlocking<Unit> {
            val pack = catalog.packFor(Component.PhotoSearch)
            val bytes = fakeModelBytes(pack.models.single().file)
            val release = CountDownLatch(1)
            val ranges = mutableListOf<String?>()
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
            assertIs<Models.State.On>(models.state(Component.PhotoSearch))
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
