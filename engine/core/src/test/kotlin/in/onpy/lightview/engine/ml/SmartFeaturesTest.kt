// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.PipelineHarness
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SmartFeaturesTest {
    private fun PipelineHarness.features(consented: Boolean = false) =
        SmartFeatures(
            fakeCatalog(),
            models,
            ModelFetcher(models, { Long.MAX_VALUE }, OkHttpClient()),
            store,
            { consented },
            {},
        )

    @Test
    fun `People isn't downloaded before its licence is accepted on this phone`() =
        runTest {
            val h = PipelineHarness()

            assertEquals(SmartFeatures.Download.NeedsConsent, h.features().download(Component.People))
            assertEquals(Models.State.Off, h.models.state(Component.People))
        }

    @Test
    fun `removing a component forgets what it found`() =
        runTest {
            val h = PipelineHarness().apply { indexed("a.jpg") }
            h.models.installFake(fakeCatalog().packFor(Component.PhotoSearch))
            h.analysis().slice { true }

            h.features().remove(Component.PhotoSearch)

            assertNull(h.store.imageVector(h.contentKey("a.jpg")))
            assertNull(h.analysis().pending())
        }

    @Test
    fun `analysing again finds everything again from the kept previews, reading nothing`() =
        runTest {
            val h = PipelineHarness().apply { indexed("a.jpg") }
            h.models.installFake(fakeCatalog().packFor(Component.People))
            h.analysis().slice { true }
            val opens = h.source.opens

            h.features().analyseAgain(Component.People)
            assertEquals(1, h.analysis().pending()?.left)
            h.analysis().slice { true }

            assertEquals(1, h.store.faces(h.contentKey("a.jpg")).size)
            assertEquals(opens, h.source.opens)
        }

    @Test
    fun `what a batch found before its component was removed is not written back`() =
        runTest {
            val h = PipelineHarness().apply { indexed("a.jpg") }
            val pack = fakeCatalog().packFor(Component.PhotoSearch)
            h.models.installFake(pack)
            h.analysis().pending()
            val key = h.contentKey("a.jpg")
            val late =
                DerivedStore.Record(
                    key,
                    pack.derivation(
                        Analysis.IMAGE_VERSION,
                    ),
                    DerivedStore.Result.Image(
                        FloatArray(4) {
                            1f
                        },
                    ),
                )

            h.features().remove(Component.PhotoSearch)
            h.store.record(listOf(late))

            assertNull(h.store.imageVector(key))
        }
}
