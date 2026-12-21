// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import com.sun.net.httpserver.HttpServer
import `in`.onpy.lightview.engine.Engine
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.common.MemoryPreference
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.imageVector
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.comparerAddOn
import `in`.onpy.lightview.engine.models.fakeCatalog
import `in`.onpy.lightview.engine.models.fakeModelBytes
import `in`.onpy.lightview.engine.models.finderAddOn
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.models.textPack
import `in`.onpy.lightview.engine.smart.analysis.Pass
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.smart.analysis.left
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.derived.UnitVector
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.engine.testDatabases
import `in`.onpy.lightview.engine.testPlatform
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class SmartFeaturesTest {
    private val requested = mutableListOf<String>()
    private val refused = mutableSetOf<String>()

    private val prefs = MemoryPreference(SmartPreferences(Component.entries.map { it.id }.toSet()))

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
    private fun served() =
        PipelineHarness(
            models =
                Models(
                    Files.createTempDirectory("models").toFile(),
                    fakeCatalog("http://127.0.0.1:${server.address.port}/"),
                ),
        )

    private fun PipelineHarness.downloading(): SmartFeatures {
        val fetcher =
            ModelFetcher(
                models,
                { Long.MAX_VALUE },
                OkHttpClient(),
                hosts = setOf("127.0.0.1"),
                schemes = setOf("http"),
                floorBytes = 0,
            )
        return SmartFeatures(models, fetcher, store, prefs, FakeWorkRequests(), { true }, wants())
    }

    private fun PipelineHarness.features(prefs: Preference<SmartPreferences> = this@SmartFeaturesTest.prefs) =
        SmartFeatures(
            models,
            ModelFetcher(models, { Long.MAX_VALUE }, OkHttpClient(), floorBytes = 0),
            store,
            prefs,
            FakeWorkRequests(),
            { true },
            wants(),
        )

    private fun wants() = ModelWants(File(Files.createTempDirectory("wants").toFile(), "model-downloads"))

    private fun SmartFeatures.people() = features.value.first { it.component == Component.People }

    private fun PipelineHarness.peopleOn() {
        val plans = fakeCatalog()
        models.installFake(plans.packFor(Component.People))
        models.installFake(plans.finderAddOn)
    }

    private val secondComparer =
        fakeCatalog()
            .comparerAddOn.models
            .single()
            .file

    @Test
    fun `a failed download for Most accurate keeps Standard and says why`() =
        runBlocking<Unit> {
            val h = served().apply { peopleOn() }
            val features = h.downloading()
            refused += secondComparer

            assertIs<SmartFeatures.ModeChange.Failed>(features.setMode(PeopleMode.MostAccurate))
            assertEquals(PeopleMode.Standard, prefs.value.peopleMode)
            assertIs<SmartFeatures.Changing.Failed>(features.people().modeChange)
        }

    @Test
    fun `a pack only a mode not committed uses is removed`() =
        runTest {
            val h = PipelineHarness().apply { peopleOn() }
            h.models.installFake(fakeCatalog().comparerAddOn)

            h.features().tidy()

            assertEquals(Models.State.Off, h.models.state(fakeCatalog().comparerAddOn))
        }

    @Test
    fun `in Most accurate People's size counts Standard's packs as well as the mode's`() =
        runTest {
            val h = PipelineHarness().apply { peopleOn() }
            val plans = fakeCatalog()
            h.models.installFake(plans.comparerAddOn)
            prefs.update { it.copy(peopleMode = PeopleMode.MostAccurate) }

            val packs = listOf(plans.packFor(Component.People), plans.finderAddOn, plans.comparerAddOn)
            assertEquals(packs.sumOf { it.installedBytes }, h.features().people().installedBytes)
        }

    @Test
    fun `removing People resets its mode to Standard`() =
        runTest {
            val h = PipelineHarness().apply { peopleOn() }
            prefs.update { it.copy(peopleMode = PeopleMode.MostAccurate) }

            h.features().remove(Component.People)

            assertEquals(PeopleMode.Standard, prefs.value.peopleMode)
        }

    @Test
    fun `People isn't downloaded before its licence is accepted on this phone`() =
        runTest {
            val h = PipelineHarness()

            assertEquals(
                SmartFeatures.Download.NeedsConsent,
                h.features(MemoryPreference(SmartPreferences())).download(Component.People),
            )
            assertEquals(Models.State.Off, h.models.state(Component.People))
        }

    @Test
    fun `removing Photo search deletes its model and the vectors it made`() =
        runTest {
            val h = PipelineHarness().apply { indexed("a.jpg") }
            h.models.installFake(fakeCatalog().packFor(Component.PhotoSearch))
            h.analysis().slice { true }

            h.features().remove(Component.PhotoSearch)

            assertEquals(Models.State.Off, h.models.state(Component.PhotoSearch))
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
    fun `what a batch found before its component was removed is not written back`() =
        runTest {
            val h = PipelineHarness().apply { indexed("a.jpg") }
            val plans = fakeCatalog()
            h.models.installFake(plans.packFor(Component.PhotoSearch))
            h.analysis().pending()
            val key = h.contentKey("a.jpg")
            val pass = plans.plan(Component.PhotoSearch, PeopleMode.Standard).passes.single() as Pass.Encode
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
            val plans = fakeCatalog()
            h.models.installFake(plans.packFor(Component.People))
            h.models.installFake(plans.finderAddOn)
            val features = h.features()
            // The user removes People while the medium finder is on its first photo.
            val runtime =
                FakeRuntime().apply {
                    sees = { model, _ ->
                        if (model.name == "scrfd-2.5g") runBlocking { features.remove(Component.People) }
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
    fun `a medium finder that won't load leaves People on, a base model that won't is broken`() =
        runTest {
            val h = PipelineHarness()
            val plans = fakeCatalog()
            h.models.installFake(plans.packFor(Component.People))
            h.models.installFake(plans.finderAddOn)
            val features = h.features()

            fun people() =
                features.features.value
                    .first { it.component == Component.People }
                    .state

            features.unloadable(plans.finderAddOn, "won't load")
            assertEquals(SmartFeatures.State.On, people())

            features.unloadable(plans.packFor(Component.People), "won't load")
            assertIs<SmartFeatures.State.Broken>(people())
        }

    @Test
    fun `turning People on installs the base pack and the medium finder, and removing it removes both`() =
        runBlocking<Unit> {
            val h = served()
            val plans = fakeCatalog()

            val features = h.downloading()

            assertEquals(SmartFeatures.Download.Installed, features.download(Component.People))
            assertIs<Models.State.On>(h.models.state(plans.packFor(Component.People)))
            assertIs<Models.State.On>(h.models.state(plans.finderAddOn))

            features.remove(Component.People)
            assertEquals(Models.State.Off, h.models.state(plans.packFor(Component.People)))
            assertEquals(Models.State.Off, h.models.state(plans.finderAddOn))
        }

    @Test
    fun `Photo search's size counts its text pack, and turning it on installs both packs`() =
        runBlocking<Unit> {
            val h = served()
            val plans = fakeCatalog()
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
    fun `a medium finder that is broken shows as one more file, and downloading it again makes refining due`() =
        runBlocking<Unit> {
            val h = served().apply { indexed("a.jpg") }
            val plans = fakeCatalog()
            h.models.installFake(plans.packFor(Component.People))
            h.models.installFake(plans.finderAddOn)
            val features = h.downloading()
            val runtime = FakeRuntime().apply { broken = { it.name == "scrfd-2.5g" } }
            val analysis = h.analysis(runtime, unloadable = features::unloadable)

            fun people() = features.features.value.first { it.component == Component.People }
            analysis.slice { true }

            assertEquals(SmartFeatures.State.On, people().state)
            assertEquals(listOf(plans.finderAddOn.id), people().missing.map { it.id })
            assertNull(analysis.pending())

            runtime.broken = { false }
            features.download(Component.People)

            assertEquals(emptyList(), people().missing)
            assertNotNull(analysis.pending())
            assertEquals(mapOf(PassId.Refine to 1), analysis.left())
        }

    @Test
    fun `a medium finder that fails to download leaves People on and says why, and again fetches only it`() =
        runBlocking<Unit> {
            val h = served()
            val plans = fakeCatalog()
            val features = h.downloading()
            refused +=
                plans.finderAddOn.models
                    .single()
                    .file

            val failed = features.download(Component.People)

            val people = features.features.value.first { it.component == Component.People }
            assertIs<SmartFeatures.Download.Failed>(failed)
            assertEquals(SmartFeatures.State.On, people.state)
            assertEquals(listOf(plans.finderAddOn.id), people.missing.map { it.id })
            assertNotNull(people.lastFailure)

            refused.clear()
            requested.clear()
            features.download(Component.People)

            assertEquals(
                listOf(
                    plans.finderAddOn.models
                        .single()
                        .file,
                ),
                requested,
            )
            assertEquals(
                emptyList(),
                features.features.value
                    .first { it.component == Component.People }
                    .missing,
            )
        }
}
