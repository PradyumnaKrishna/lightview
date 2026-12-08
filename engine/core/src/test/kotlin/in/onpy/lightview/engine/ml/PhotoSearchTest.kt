// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.Wait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class PhotoSearchTest {
    private val plans = fakeCatalog()
    private val pass = plans.plan(Component.PhotoSearch, PeopleMode.Standard).passes.single() as Pass.Encode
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
            models,
            ModelFetcher(models, { Long.MAX_VALUE }, OkHttpClient()),
            store,
            { true },
            {},
            { PeopleMode.Standard },
            {},
            { true },
        ),
        store,
        { 0 },
        towers,
        analysis::release,
        scope,
    )

    @Test
    fun `words search what is in photos only once both packs are on`() =
        runTest {
            val h = searchable(textPack = false).apply { encoded() }

            assertEquals(PhotoSearch.Scores.NotAvailable(PhotoSearch.Why.NeedsDownload), h.search().scores("dog"))

            h.models.installFake(plans.textPack)
            assertIs<PhotoSearch.Scores.Ready>(h.search().scores("dog"))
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
}
