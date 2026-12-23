// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.sun.net.httpserver.HttpServer
import `in`.onpy.lightview.engine.Engine
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.imageVector
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.fakeModelBytes
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.smart.analysis.Pass
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import `in`.onpy.lightview.engine.smart.analysis.textPack
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.derived.UnitVector
import `in`.onpy.lightview.engine.testDatabases
import `in`.onpy.lightview.engine.testPlatform
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import `in`.onpy.lightview.engine.work.Lane
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class SmartFeaturesTest {
    private val requested = mutableListOf<String>()
    private val refused = mutableSetOf<String>()

    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val file = ex.requestURI.path.removePrefix("/")
                requested += file
                if (file in refused) {
                    ex.sendResponseHeaders(404, -1)
                } else {
                    val bytes = fakeModelBytes(file)
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                ex.close()
            }
            start()
        }

    @AfterTest
    fun stopServer() = server.stop(0)

    // Its models install from the test's server.
    private fun served() = PipelineHarness(plans = fakePlans("http://127.0.0.1:${server.address.port}/"))

    private fun PipelineHarness.downloading(): SmartFeatures {
        val fetcher =
            ModelFetcher(
                models,
                { Long.MAX_VALUE },
                hosts = setOf("127.0.0.1"),
                schemes = setOf("http"),
                floorBytes = 0,
                registryUrl = null,
            )
        return SmartFeatures(plans, fetcher, store, FakeWorkRequests(), wants())
    }

    private fun PipelineHarness.features() =
        SmartFeatures(
            plans,
            ModelFetcher(models, { Long.MAX_VALUE }, floorBytes = 0, registryUrl = null),
            store,
            FakeWorkRequests(),
            wants(),
        )

    private fun wants() = ModelWants(File(Files.createTempDirectory("wants").toFile(), "model-downloads"))

    @Test
    fun `removing Photo search deletes its model and the vectors it made`() =
        runTest {
            val h = PipelineHarness().apply { indexed("a.jpg") }
            h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
            h.analysis().slice { true }

            h.features().remove(Component.PhotoSearch)

            assertEquals(Models.State.Off, h.models.state(fakePlans().packFor(Component.PhotoSearch)))
            assertNull(h.store.images.activeSet())
            assertNull(h.imageVector(h.contentKey("a.jpg")))
            assertNull(h.analysis().pending())
        }

    @Test
    fun `removing Photo search withdraws its download that hasn't started`() =
        runBlocking {
            val root = Files.createTempDirectory("engine").toFile()
            val clock = MutableClock()
            try {
                Engine(testPlatform(root, clock), testDatabases(), Activity(clock)).use { engine ->
                    // The test platform's jobs start nothing, so the download waits for one.
                    val download =
                        async(start = CoroutineStart.UNDISPATCHED) {
                            engine.smartFeatures.downloads.download(Component.PhotoSearch)
                        }

                    engine.smartFeatures.remove(Component.PhotoSearch)

                    assertEquals(ModelDownloads.Outcome.Cancelled, withTimeout(5.seconds) { download.await() })
                }
            } finally {
                root.deleteRecursively()
            }
        }

    @Test
    fun `removing Photo search gives the space of its vectors back, though the daily look was done`() =
        runBlocking {
            val root = Files.createTempDirectory("engine").toFile()
            val clock = MutableClock()
            val file = File(root, "derived.db")
            val databases = testDatabases(derived = JdbcSqliteDriver("jdbc:sqlite:${file.path}"))
            databases.derived.transaction {
                repeat(3_000) {
                    databases.derived.derivedQueries.putImageVector("k$it", "encoder", 1, ByteArray(4_000), 1.0)
                }
            }
            try {
                Engine(testPlatform(root, clock), databases, Activity(clock)).use { engine ->
                    val tidy = engine.lanes.pipelines.getValue(Lane.Tidy)
                    tidy.run(Instant.MAX)
                    val before = file.length()

                    engine.smartFeatures.remove(Component.PhotoSearch)
                    tidy.run(Instant.MAX)

                    assertTrue(file.length() < before / 10, "${file.length()} bytes of $before")
                }
            } finally {
                root.deleteRecursively()
            }
        }

    @Test
    fun `what a batch found before its component was removed is not written back`() =
        runTest {
            val h = PipelineHarness().apply { indexed("a.jpg") }
            val plans = fakePlans()
            h.models.installFake(plans.packFor(Component.PhotoSearch))
            h.analysis().pending()
            val key = h.contentKey("a.jpg")
            val pass = plans.plan(Component.PhotoSearch).passes.single() as Pass.Encode
            val late =
                DerivedStore.Record(
                    key,
                    pass.id,
                    pass.derivation,
                    DerivedStore.Result.Image(UnitVector.of(FloatArray(4) { 1f })!!.first, pass.set),
                )

            h.features().remove(Component.PhotoSearch)
            h.store.record(listOf(late))

            assertNull(h.imageVector(key))
        }

    @Test
    fun `removing People during a pass leaves nothing of it behind`() =
        runTest {
            val h = PipelineHarness().apply { indexed("a.jpg", "b.jpg") }
            val plans = fakePlans()
            h.models.installFake(plans.packFor(Component.People))
            val features = h.features()
            // The user removes People while the finder is on its first photo.
            val runtime =
                FakeRuntime().apply {
                    sees = { model, _ ->
                        if (model.role == Role.FaceDetector) runBlocking { features.remove(Component.People) }
                        null
                    }
                }

            h.analysis(runtime).slice { true }

            assertEquals(emptyList(), h.store.faceRows())
            assertEquals(
                0,
                h.catalog.db.analysisQueries
                    .analysisStateCount()
                    .executeAsOne(),
            )
            assertNull(h.analysis().pending())
        }

    @Test
    fun `an add-on that won't load leaves Photo search on, a base model that won't is broken`() =
        runTest {
            val h = PipelineHarness()
            val plans = fakePlans()
            h.models.installFake(plans.packFor(Component.PhotoSearch))
            h.models.installFake(plans.textPack)
            val features = h.features()

            fun search() =
                features.features.value
                    .first { it.component == Component.PhotoSearch }
                    .state

            features.unloadable(plans.textPack, "won't load")
            assertEquals(SmartFeatures.State.On, search())

            features.unloadable(plans.packFor(Component.PhotoSearch), "won't load")
            assertIs<SmartFeatures.State.Broken>(search())
        }

    @Test
    fun `turning People on installs its pack, and removing it removes it`() =
        runBlocking<Unit> {
            val h = served()
            val plans = fakePlans()
            val features = h.downloading()

            assertEquals(SmartFeatures.Download.Installed, features.download(Component.People))
            assertIs<Models.State.On>(h.models.state(plans.packFor(Component.People)))

            features.remove(Component.People)
            assertEquals(Models.State.Off, h.models.state(plans.packFor(Component.People)))
        }

    @Test
    fun `Photo search's size counts its text pack, and turning it on installs both packs`() =
        runBlocking<Unit> {
            val h = served()
            val plans = fakePlans()
            val features = h.downloading()
            val packs = listOf(plans.packFor(Component.PhotoSearch), plans.textPack)

            assertEquals(
                packs.sumOf { it.downloadBytes },
                features.features.value
                    .first { it.component == Component.PhotoSearch }
                    .downloadBytes,
            )
            assertEquals(SmartFeatures.Download.Installed, features.download(Component.PhotoSearch))
            packs.forEach { assertIs<Models.State.On>(h.models.state(it)) }
        }

    @Test
    fun `an add-on that fails to download leaves Photo search on and says why, and again fetches only it`() =
        runBlocking<Unit> {
            val h = served()
            val plans = fakePlans()
            val features = h.downloading()
            val textFile =
                plans.textPack.downloads
                    .first()
                    .file
            refused += textFile

            val failed = features.download(Component.PhotoSearch)

            val search = features.features.value.first { it.component == Component.PhotoSearch }
            assertIs<SmartFeatures.Download.Failed>(failed)
            assertEquals(SmartFeatures.State.On, search.state)
            assertEquals(listOf(plans.textPack.id), search.missing.map { it.id })
            assertEquals(failed, search.lastFailure)

            refused.clear()
            requested.clear()
            assertEquals(SmartFeatures.Download.Installed, features.download(Component.PhotoSearch))
            assertEquals(plans.textPack.downloads.map { it.file }, requested)
        }
}
