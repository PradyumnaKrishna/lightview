// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.photosearch

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.search.Clause
import `in`.onpy.lightview.engine.browse.search.Filter
import `in`.onpy.lightview.engine.browse.search.MediaType
import `in`.onpy.lightview.engine.browse.search.Search
import `in`.onpy.lightview.engine.browse.search.SearchIndex
import `in`.onpy.lightview.engine.browse.search.SearchRequest
import `in`.onpy.lightview.engine.library.details.PlaceProcessor
import `in`.onpy.lightview.engine.media.places.placeLine
import `in`.onpy.lightview.engine.media.places.placesTable
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.smart.ModelWants
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.Pass
import `in`.onpy.lightview.engine.smart.analysis.Progress
import `in`.onpy.lightview.engine.smart.analysis.Towers
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import `in`.onpy.lightview.engine.smart.analysis.textPack
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.derived.UnitVector
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.Wait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

class PhotoSearchTest {
    private val plans = fakePlans()
    private val pass = plans.plan(Component.PhotoSearch).passes.single() as Pass.Encode
    private val text = plans.textPack.model(Role.TextEncoder)

    /** Each photo's cosine to the query, whose vector is the first axis. */
    private val cosines = mapOf("a.jpg" to 1f, "b.jpg" to 0.5f, "c.jpg" to 0f, "d.jpg" to 0.06f)

    private val runtime = FakeRuntime().apply { reads = { at(1f) } }

    /** Never advanced unless a test does: the idle close waits on it. */
    private val idle = TestScope()

    private fun at(cosine: Float) =
        FloatArray(pass.encoder.image.dimension).also {
            it[0] = cosine
            it[1] = sqrt(1 - cosine * cosine)
        }

    private suspend fun searchable(textPack: Boolean = true) =
        PipelineHarness().apply {
            indexed(*cosines.keys.toTypedArray())
            models.installFake(plans.packFor(Component.PhotoSearch))
            if (textPack) models.installFake(plans.textPack)
        }

    private suspend fun PipelineHarness.encoded(names: Collection<String> = cosines.keys) {
        analysis(runtime).pending()
        store.record(
            cosines.filterKeys { it in names }.map { (name, cosine) ->
                DerivedStore.Record(
                    contentKey(name),
                    pass.id,
                    pass.derivation,
                    DerivedStore.Result.Image(UnitVector.of(at(cosine))!!.first, pass.set),
                )
            },
        )
        store.images.cover()
    }

    private fun PipelineHarness.search(
        scope: CoroutineScope = idle,
        analysis: Analysis = analysis(runtime),
        towers: Towers = Towers(),
    ) = PhotoSearch(
        plans,
        models,
        runtime,
        SmartFeatures(
            plans,
            ModelFetcher(models, { Long.MAX_VALUE }, floorBytes = 0),
            store,
            FakeWorkRequests(),
            ModelWants(File(Files.createTempDirectory("wants").toFile(), "model-downloads")),
        ),
        store.images,
        FirstIndexing(store.images, analysis.counts) { 0 },
        towers,
        analysis::release,
        scope,
    )

    private fun PipelineHarness.ids(vararg names: String) = names.map { catalog.assetAt(it)!!.id }

    private fun PipelineHarness.finder(search: PhotoSearch = search()) =
        Search(SearchIndex(catalog.db), search, clock, catalog.db)

    private suspend fun Search.items(words: String) = search(SearchRequest(words)).items

    @Test
    fun `words search what is in photos only once both packs are on`() =
        runTest {
            val h = searchable(textPack = false).apply { encoded() }

            assertEquals(PhotoSearch.Scores.NotAvailable(PhotoSearch.Why.NeedsDownload), h.search().scores("dog"))

            h.models.installFake(plans.textPack)
            assertIs<PhotoSearch.Scores.Ready>(h.search().scores("dog"))
        }

    @Test
    fun `pictures are compared once every photo was looked at, and still are as photos come later`() =
        runTest {
            val h = searchable()
            val analysis = h.analysis(runtime)
            var photosLeft = 1
            analysis.slice { photosLeft-- > 0 }
            val search = h.search(analysis = analysis)

            assertEquals(PhotoSearch.Scores.NotAvailable(PhotoSearch.Why.Indexing), search.scores("dog"))

            analysis.slice { true }
            assertIs<PhotoSearch.Scores.Ready>(search.scores("dog"))

            h.indexed("later.jpg")
            assertIs<PhotoSearch.Scores.Ready>(search.scores("dog"))
        }

    @Test
    fun `the first indexing isn't over while photos are still to come, and counts them`() =
        runTest {
            val h = searchable()
            val analysis = h.analysis(runtime)
            analysis.slice { true }
            var coming = 4
            val indexing = FirstIndexing(h.store.images, analysis.counts) { coming }

            assertEquals(
                Progress(left = 4, total = 8, firstPassDone = false),
                indexing.progress().first().getValue(AnalysisKind.Image),
            )

            coming = 0
            assertTrue(indexing.over())
        }

    @Test
    fun `a text tower that won't open isn't tried again until downloaded again`() =
        runTest {
            val h = searchable().apply { encoded() }
            val search = h.search()
            runtime.broken = { it == text }
            search.scores("dog")

            runtime.broken = { false }

            assertEquals(PhotoSearch.Scores.NotAvailable(PhotoSearch.Why.CantLoad), search.scores("dog"))
        }

    @Test
    fun `without room for both towers, the text tower waits for the image encoder and holds it back until idle`() =
        runTest {
            val h = searchable()
            val towers = Towers(roomForBoth = { false })
            val analysis = h.analysis(runtime, towers = towers)
            var photosLeft = 1
            analysis.slice { photosLeft-- > 0 }
            // The photos left came after the first indexing.
            h.store.images.cover()
            val search = h.search(analysis = analysis, towers = towers)

            search.scores("dog")

            assertEquals(listOf(pass.encoder), runtime.closed)
            assertEquals(Pipeline.Slice.Waiting(Wait.Memory), analysis.slice { true })
            assertEquals(1, runtime.encoded)

            idle.testScheduler.advanceTimeBy(PhotoSearch.IDLE.toMillis() + 1)
            idle.testScheduler.runCurrent()
            h.clock.advance(Analysis.REST)
            analysis.slice { true }
            assertEquals(cosines.size, runtime.encoded)
        }

    @Test
    fun `a search cancelled while it waits for the image encoder leaves the image pass free`() =
        runTest {
            val h = searchable().apply { encoded() }
            val towers = Towers(roomForBoth = { false })
            val analysis = h.analysis(runtime, towers = towers)
            val search = h.search(analysis = analysis, towers = towers)
            // An image encoder still open somewhere.
            val open = towers.lease()

            val waiting = launch(Dispatchers.Default) { search.scores("dog") }
            withContext(Dispatchers.Default) { while (!towers.textHolds) delay(1) }
            waiting.cancelAndJoin()
            open?.close()

            assertNotNull(towers.lease(), "the image pass may open its encoder again")
        }

    @Test
    fun `the same words searched again with other chips run the text tower once`() =
        runTest {
            val h = searchable().apply { encoded() }
            var encodes = 0
            runtime.reads = {
                encodes++
                at(1f)
            }
            val search = h.finder()

            search.items("dog")
            search.search(SearchRequest("dog", listOf(Clause(Filter.Type(MediaType.Photo)))))

            assertEquals(1, encodes)
        }

    @Test
    fun `release lets the vectors a search read go`() =
        runTest {
            val h = searchable().apply { encoded() }
            val search = h.search()
            search.scores("dog")
            val read = h.store.images.vectors(pass.set)

            search.release()

            assertNotSame(read, h.store.images.vectors(pass.set))
        }

    @Test
    fun `a photo encoded after a search is found by the next`() =
        runTest {
            val h = searchable().apply { encoded(listOf("a.jpg")) }
            val search = h.finder()
            assertEquals(h.ids("a.jpg"), search.items("dog"))

            h.encoded(listOf("b.jpg"))
            assertEquals(h.ids("a.jpg", "b.jpg"), search.items("dog"))
        }

    @Test
    fun `a photo whose analysis is forgotten after a search is not found by the next`() =
        runTest {
            val h = searchable().apply { encoded(listOf("a.jpg", "b.jpg")) }
            val search = h.finder()
            assertEquals(h.ids("a.jpg", "b.jpg"), search.items("dog"))

            h.store.forget(listOf(h.contentKey("a.jpg")))
            assertEquals(h.ids("b.jpg"), search.items("dog"))
        }

    @Test
    fun `a place named in the words filters with a lower floor, and its name never reaches the text tower`() =
        runTest {
            val h = searchable().apply { encoded() }
            h.catalog.driver.execute(
                null,
                "UPDATE asset_metadata SET latitude = 15.544, longitude = 73.755 WHERE asset_id IN " +
                    h.ids("a.jpg", "b.jpg", "d.jpg").joinToString(",", "(", ")") { "'$it'" },
                0,
            )
            PlaceProcessor(h.catalog.db, { placesTable(placeLine(1, "Panaji", 15.4909, 73.8278)) }).process()
            val asked = mutableListOf<List<Int>>()
            runtime.reads = { ids ->
                asked += ids.toList()
                at(1f)
            }
            val search = h.search()

            // d scores 0.06: under the floor alone, over it among one place's photos.
            assertEquals(h.ids("a.jpg", "b.jpg", "d.jpg"), h.finder(search).items("dog in panaji"))
            val forPlace = asked.toList()
            asked.clear()
            search.scores("dog")
            assertEquals(asked, forPlace)
        }
}
