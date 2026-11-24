// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.library.IssueKind
import `in`.onpy.lightview.engine.pipeline.Pipeline
import `in`.onpy.lightview.engine.pipeline.RepairKind
import `in`.onpy.lightview.engine.pipeline.RepairTarget
import `in`.onpy.lightview.engine.work.Derivations
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnalysisTest {
    private val photos = arrayOf("a.jpg", "b.jpg", "c.jpg")

    private suspend fun library(): PipelineHarness =
        PipelineHarness().apply {
            indexed(*photos)
            Component.entries.forEach { models.installFake(fakeCatalog().packFor(it)) }
        }

    private fun PipelineHarness.keys() = photos.map(::contentKey)

    @Test
    fun `finds faces and image vectors in every kept preview`() =
        runTest {
            val h = library()

            assertEquals(Pipeline.Slice.Done, h.analysis().slice { true })

            assertTrue(h.keys().all { h.store.faces(it).size == 1 && h.store.imageVector(it) != null })
            assertNull(h.analysis().pending())
        }

    @Test
    fun `a pre-processing bump analyses again from kept previews with no reads`() =
        runTest {
            val h = library()
            h.analysis().slice { true }
            val opens = h.source.opens
            val runtime = FakeRuntime()
            val bumped = PipelineHarness.Tuning(derivations = Derivations(faces = Analysis.FACES_VERSION + 1))

            val again = h.analysis(runtime, tuning = bumped)
            assertEquals(photos.size, again.pending()?.left)
            again.slice { true }

            assertEquals(opens, h.source.opens)
            assertEquals(photos.size, runtime.detected)
            // Image vectors were derived from the same pack and pre-processing: left as they were.
            assertEquals(0, runtime.encoded)
            assertNull(again.pending())
        }

    @Test
    fun `a face found again by a new analysis keeps its ID, and so its group`() =
        runTest {
            val h = library()
            h.analysis().slice { true }
            val before =
                h.store
                    .faceRows()
                    .map { it.id }
                    .toSet()
            val bumped = PipelineHarness.Tuning(derivations = Derivations(faces = Analysis.FACES_VERSION + 1))

            h.analysis(FakeRuntime(), tuning = bumped).slice { true }

            assertEquals(
                before,
                h.store
                    .faceRows()
                    .map { it.id }
                    .toSet(),
            )
        }

    @Test
    fun `a photo that keeps crashing a model is set aside after its last attempt`() =
        runTest {
            val h = PipelineHarness().apply { indexed("a.jpg") }
            h.models.installFake(fakeCatalog().packFor(Component.PhotoSearch))
            val runtime = FakeRuntime().apply { crashOn = { true } }
            val attempts = WorkAttempts(h.catalog.db, h.clock)

            repeat(attempts.maxAttempts) {
                assertNotNull(h.analysis(runtime).pending())
                assertFailsWith<SimulatedModelCrash> { h.analysis(runtime).slice { true } }
                // The process died; the next one closes what it left open.
                attempts.closeInterrupted()
                h.clock.advance(Duration.ofDays(2))
            }

            assertNull(h.analysis(runtime).pending())
            val problem = h.issues().list().single()
            assertEquals(WorkAttempts.Stage.Analysis, problem.stage)
            assertEquals(IssueKind.SetAside, problem.kind)
        }

    @Test
    fun `a model that won't load stops its kind while the others go on`() =
        runTest {
            val h = library()
            val runtime = FakeRuntime().apply { broken = setOf(Role.FaceDetector) }
            val analysis = h.analysis(runtime)

            analysis.slice { true }

            assertTrue(h.keys().all { h.store.imageVector(it) != null && h.store.faces(it).isEmpty() })
            assertNull(analysis.pending())
        }

    @Test
    fun `a model whose files changed on the phone is marked broken`() =
        runTest {
            val h = library()
            val file = (h.models.state(Component.People) as Models.State.On).files.getValue(Role.FaceDetector)
            file.writeBytes(file.readBytes().reversedArray())

            h.analysis(FakeRuntime().apply { broken = setOf(Role.FaceDetector) }).slice { true }

            assertIs<Models.State.Broken>(h.models.state(Component.People))
        }

    @Test
    fun `a rebuilt catalog knows what was analysed without analysing again`() =
        runTest {
            val h = library()
            h.analysis().slice { true }

            val rebuilt = h.rebuilt()
            rebuilt.list()
            rebuilt.readDetails()
            rebuilt.fetchPreviews()
            rebuilt.store.mirror()

            assertNull(rebuilt.analysis().pending())
        }

    @Test
    fun `a photo deleted from the phone takes what was found in it`() =
        runTest {
            val h = library()
            h.analysis().slice { true }
            val key = h.contentKey("a.jpg")
            h.source.remove("a.jpg")
            h.list()

            h.maintenance().deleteGone(
                h
                    .issues()
                    .gone()
                    .files
                    .map { it.id }
                    .toSet(),
            )

            assertEquals(emptyList(), h.store.faces(key))
            assertNull(h.store.imageVector(key))
        }

    @Test
    fun `a preview fetched again is analysed again once it is replaced`() =
        runTest {
            val h = library()
            h.analysis().slice { true }
            val asset = h.catalog.assetAt("a.jpg")!!.id

            h.maintenance().run(RepairTarget.Items(setOf(asset)), setOf(RepairKind.PreviewAgain))
            assertNull(h.analysis().pending())
            h.fetchPreviews()

            assertEquals(1, h.analysis().pending()?.left)
        }

    /** What [FakePixelDecoder] makes of [locator]'s kept preview: how a fake model tells photos apart. */
    private fun PipelineHarness.pixelsOf(locator: String) =
        FakePixelDecoder().decode(files.master(contentKey(locator)), 8)!!.rgb

    @Test
    fun `a crash counts against the photo it happened on alone`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakeCatalog().packFor(Component.PhotoSearch))
            val crashing = h.pixelsOf("c.jpg")
            val runtime = FakeRuntime().apply { crashOn = { it.rgb.contentEquals(crashing) } }

            assertFailsWith<SimulatedModelCrash> { h.analysis(runtime).slice { true } }
            WorkAttempts(h.catalog.db, h.clock).closeInterrupted()

            assertEquals(listOf("c.jpg"), h.issues().list().map { it.name })
        }

    @Test
    fun `a preview asked for again during a batch isn't kept from the old one`() =
        runTest {
            val h = library()
            val asset = h.catalog.assetAt("a.jpg")!!.id
            val last = h.pixelsOf("a.jpg")
            // The repair lands while the batch analyses its last photo (the oldest, a.jpg).
            val runtime =
                FakeRuntime().apply {
                    crashOn = {
                        if (it.rgb.contentEquals(last)) {
                            runBlocking {
                                h.maintenance().run(
                                    RepairTarget.Items(setOf(asset)),
                                    setOf(RepairKind.PreviewAgain),
                                )
                            }
                        }
                        false
                    }
                }

            h.analysis(runtime).slice { true }
            h.fetchPreviews()

            assertEquals(1, h.analysis().pending()?.left)
        }
}
