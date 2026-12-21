// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.facesOf
import `in`.onpy.lightview.engine.imageVector
import `in`.onpy.lightview.engine.library.tidy.RepairKind
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.Detection
import `in`.onpy.lightview.engine.models.FakePixelDecoder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.SimulatedModelCrash
import `in`.onpy.lightview.engine.models.comparerAddOn
import `in`.onpy.lightview.engine.models.fakeCatalog
import `in`.onpy.lightview.engine.models.fakeFace
import `in`.onpy.lightview.engine.models.finderAddOn
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.engine.system.health.IssueKind
import `in`.onpy.lightview.engine.system.health.ProblemGroup
import `in`.onpy.lightview.engine.work.Conditions
import `in`.onpy.lightview.engine.work.LaneState
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.Power
import `in`.onpy.lightview.engine.work.Rules
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.engine.work.testContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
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

            assertTrue(h.keys().all { h.facesOf(it).size == 1 && h.imageVector(it) != null })
            assertNull(h.analysis().pending())
        }

    @Test
    fun `an archived photo is neither analysed nor left to analyse`() =
        runTest {
            val h = library()
            val archived = h.catalog.assetAt("a.jpg")!!.id
            val fingerprint =
                h.catalog.db.assetMetadataQueries
                    .fingerprintsOf(
                        listOf(archived),
                    ).executeAsOne()
                    .fingerprint!!
            h.choices.marks.mark(setOf(Fingerprint(fingerprint)), Mark.Archived, true)

            h.analysis().slice { true }

            assertTrue(h.facesOf(h.contentKey("a.jpg")).isEmpty())
            assertNull(h.analysis().pending())
        }

    private suspend fun searching(): PipelineHarness =
        PipelineHarness().apply {
            indexed(*photos)
            models.installFake(fakeCatalog().packFor(Component.PhotoSearch))
        }

    private fun imagePass(plans: ModelCatalog = fakeCatalog()) =
        plans.plan(Component.PhotoSearch, PeopleMode.Standard).passes.single() as Pass.Encode

    @Test
    fun `a stopped image pass goes on with the photos it hasn't encoded`() =
        runTest {
            val h = searching()
            var asked = 0
            h.analysis().slice { asked++ < 1 }
            val runtime = FakeRuntime()

            h.analysis(runtime).slice { true }

            assertEquals(photos.size - 1, runtime.encoded)
        }

    @Test
    fun `a new image set is read only once every photo has it`() =
        runTest {
            val h = searching()
            h.analysis().slice { true }
            val bumped = fakeCatalog(imageVersion = Analysis.IMAGE_VERSION + 1)
            val even = FakeRuntime().apply { encodes = { FloatArray(768) { 0.5f } } }

            fun evens() = h.keys().count { key -> h.imageVector(key)!!.let { v -> v.all { abs(it - v[0]) < 0.001f } } }
            var asked = 0
            h.analysis(even, plans = bumped).slice { asked++ < 1 }

            assertEquals(imagePass().set, h.store.images.activeSet())
            assertEquals(0, evens())

            h.analysis(even, plans = bumped).slice { true }

            assertEquals(imagePass(bumped).set, h.store.images.activeSet())
            assertEquals(photos.size, evens())
        }

    @Test
    fun `a pre-processing bump analyses again from kept previews with no reads`() =
        runTest {
            val h = library()
            h.analysis().slice { true }
            val opens = h.source.opens
            val runtime = FakeRuntime()
            val bumped = fakeCatalog(facesVersion = Analysis.FACES_VERSION + 1)

            val again = h.analysis(runtime, plans = bumped)
            assertEquals(photos.size, again.pending()?.left)
            again.slice { true }

            assertEquals(opens, h.source.opens)
            assertEquals(photos.size, runtime.detected)
            // Image vectors were derived from the same pack and pre-processing: left as they were.
            assertEquals(0, runtime.encoded)
            assertNull(again.pending())
        }

    @Test
    fun `a face found again by a new analysis keeps its ID, its group and the user's choices`() =
        runTest {
            val h = library()
            h.analysis().slice { true }
            h.regrouped()
            val keys =
                h.catalog.db.peopleQueries
                    .allFaces()
                    .executeAsList()
                    .map { FaceKey.parse(it.face_key)!! }
            val asha = h.choices.people.create(keys, DisplayName.parse("Asha"))
            val before =
                h.store
                    .faceRows()
                    .map { it.id }
                    .toSet()
            val bumped = fakeCatalog(facesVersion = Analysis.FACES_VERSION + 1)

            h.analysis(FakeRuntime(), plans = bumped).slice { true }
            h.regrouped()

            assertEquals(
                before,
                h.store
                    .faceRows()
                    .map { it.id }
                    .toSet(),
            )
            assertEquals(
                setOf<String?>(asha),
                h.catalog.db.peopleQueries
                    .allFaces()
                    .executeAsList()
                    .mapTo(mutableSetOf()) { it.person_id },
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
            val problem = h.issues().list(ProblemGroup.SetAside).single()
            assertEquals(StageId.Analysis, problem.stage)
            assertEquals(IssueKind.SetAside, problem.kind)
        }

    @Test
    fun `a model that won't load holds back its pass while the others go on`() =
        runTest {
            val h = library()
            val runtime = FakeRuntime().apply { broken = { it.role == Role.FaceDetector } }
            val analysis = h.analysis(runtime)

            analysis.slice { true }

            assertTrue(h.keys().all { h.imageVector(it) != null && h.facesOf(it).isEmpty() })
            assertNull(analysis.pending())
        }

    @Test
    fun `a model whose files changed on the phone is marked broken`() =
        runTest {
            val h = library()
            val file = (h.models.state(Component.People) as Models.State.On).files.getValue(Role.FaceDetector)
            file.writeBytes(file.readBytes().reversedArray())

            h.analysis(FakeRuntime().apply { broken = { it.role == Role.FaceDetector } }).slice { true }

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

            h.retention().deleteGone(
                h
                    .issues()
                    .gone()
                    .files
                    .map { it.id }
                    .toSet(),
            )

            assertEquals(emptyList(), h.facesOf(key))
            assertNull(h.imageVector(key))
        }

    @Test
    fun `the faces People reads from the neighbour updates' copy are those stored`() =
        runTest {
            val h = library()
            h.analysis().slice { true }
            h.source.remove("a.jpg")
            h.list()
            h.retention().deleteGone(
                h
                    .issues()
                    .gone()
                    .files
                    .map { it.id }
                    .toSet(),
            )

            fun DerivedStore.Snapshot.lists() = lists.mapValues { it.value.encode().toList() }
            val cached = h.store.faces().lists()
            h.store.dropCaches()

            assertEquals(h.store.faces().lists(), cached)
        }

    @Test
    fun `a preview fetched again is analysed again once it is replaced`() =
        runTest {
            val h = library()
            h.analysis().slice { true }
            val asset = h.catalog.assetAt("a.jpg")!!.id

            h.repairs().repair(setOf(asset), setOf(RepairKind.PreviewAgain))
            assertNull(h.analysis().pending())
            h.fetchPreviews()

            assertEquals(mapOf(PassId.Faces to 1, PassId.Image to 1), h.analysis().left())
        }

    @Test
    fun `a master file the kept store doesn't hold is never read`() =
        runTest {
            val h = library()
            val key = h.contentKey("a.jpg")
            // The kept row goes and the file stays.
            h.kept.forget(listOf(key)) { File(h.files.master(it).path + ".gone") }
            val read = CopyOnWriteArrayList<File>()
            var photos = 0

            h
                .analysis(decoder = { master, side -> FakePixelDecoder().decode(master.also(read::add), side) })
                .slice { photos++ < 100 }

            assertTrue(h.files.master(key) !in read)
            assertTrue(h.files.master(h.contentKey("b.jpg")) in read)
        }

    @Test
    fun `a kept preview whose file went missing is fetched again, then analysed`() =
        runTest {
            val h = library()
            val key = h.contentKey("a.jpg")
            h.files.master(key).delete()
            // Bounded, so a batch that comes back to a missing photo fails instead of hanging.
            var photos = 0

            h.analysis().slice { photos++ < 100 }
            assertTrue(photos < 100, "came back to it: $photos")
            h.fetchPreviews()
            h.analysis().slice { photos++ < 200 }

            assertEquals(1, h.facesOf(key).size)
        }

    @Test
    fun `a kept preview that won't decode is recorded failed, not fetched again`() =
        runTest {
            val h = library()
            val key = h.contentKey("a.jpg")
            val broken = h.files.master(key)

            h
                .analysis(decoder = { file, side -> FakePixelDecoder().decode(file, side).takeIf { file != broken } })
                .slice { true }

            assertEquals(
                false,
                h.catalog.db.previewQueries
                    .isMasterAgain(key)
                    .executeAsOne(),
            )
            assertEquals(emptyMap(), h.analysis().left())
        }

    /** What [FakePixelDecoder] makes of [locator]'s kept preview: how a fake model tells photos apart. */
    private fun PipelineHarness.pixelsOf(locator: String) =
        FakePixelDecoder().decode(files.master(contentKey(locator)), 8)!!.rgb

    private suspend fun crashedOnC(): PipelineHarness {
        val h = PipelineHarness().apply { indexed(*photos) }
        h.models.installFake(fakeCatalog().packFor(Component.PhotoSearch))
        val side = imagePass().encoder.image.width
        val crashing = Pixels(8, 8, h.pixelsOf("c.jpg")).stretchedTo(side, side).rgb
        val runtime = FakeRuntime().apply { crashOn = { it.rgb.contentEquals(crashing) } }

        assertFailsWith<SimulatedModelCrash> { h.analysis(runtime).slice { true } }
        WorkAttempts(h.catalog.db, h.clock).closeInterrupted()
        return h
    }

    @Test
    fun `a crash counts against the photo it happened on alone`() =
        runTest {
            val h = crashedOnC()

            assertEquals(listOf("c.jpg"), h.issues().list(ProblemGroup.Waiting).map { it.name })
        }

    @Test
    fun `an ignored problem leaves its group for Ignored`() =
        runTest {
            val issues = crashedOnC().issues()

            issues.ignore(ProblemGroup.Waiting, ignored = true)

            assertEquals(emptyList(), issues.list(ProblemGroup.Waiting))
            assertEquals(listOf("c.jpg"), issues.list(ProblemGroup.Ignored).map { it.name })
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
                                h.repairs().repair(
                                    setOf(asset),
                                    setOf(RepairKind.PreviewAgain),
                                )
                            }
                        }
                        false
                    }
                }

            h.analysis(runtime).slice { true }
            h.fetchPreviews()

            assertEquals(mapOf(PassId.Faces to 1, PassId.Image to 1), h.analysis().left())
        }

    private suspend fun refining(addOn: Boolean = true): PipelineHarness =
        PipelineHarness().apply {
            indexed(*photos)
            models.installFake(fakeCatalog().packFor(Component.People))
            if (addOn) models.installFake(fakeCatalog().finderAddOn)
        }

    /**
     * Pixels that name their photo, every byte its index in [photos] and [late], as the
     * harness's photos share their bytes.
     */
    private fun PipelineHarness.named(): PixelDecoder {
        val all = photos + late
        return PixelDecoder { master, _ ->
            val photo = all.indexOfFirst { catalog.assetAt(it) != null && files.master(contentKey(it)) == master }
            Pixels(8, 8, ByteArray(8 * 8 * 3) { photo.toByte() })
        }
    }

    private val late = "d.jpg"

    private fun photoOf(image: Pixels) = (photos + late)[image.rgb[0].toInt()]

    private fun seeing(vararg seen: Pair<Pair<String, String>, Detection>): FakeRuntime {
        val script = seen.toMap()
        return FakeRuntime().apply {
            sees = { model, image -> script[model.name to photoOf(image)] ?: Detection(emptyList(), 0f) }
        }
    }

    private fun FakeRuntime.ranOn() = ran.map { (model, image) -> model.name to photoOf(image) }

    private val middle = fakeFace(0.25f, 0.25f, 0.75f, 0.75f)

    @Test
    fun `every photo gets the first pass before any photo gets the medium finder, a late one too`() =
        runTest {
            val h = refining()
            val runtime = FakeRuntime()
            var arrived = false
            // A photo arrives while the medium finder is on its first.
            runtime.sees = { model, _ ->
                if (model.name == "scrfd-2.5g" && !arrived) {
                    arrived = true
                    runBlocking {
                        h.source.put(late, testJpeg("2025:08:01 10:00:00"))
                        h.list()
                        h.readDetails()
                        h.fetchPreviews()
                    }
                }
                null
            }

            h.analysis(runtime, batch = 1).slice { true }

            assertEquals(
                List(photos.size) { "scrfd-500m" } + "scrfd-2.5g" + "scrfd-500m" + List(photos.size) { "scrfd-2.5g" },
                runtime.ran.map { it.first.name },
            )
        }

    @Test
    fun `People and the stage count the first pass alone while it runs, then the deeper pass`() =
        runTest {
            val h = refining()
            val analysis = h.analysis(batch = 1)
            assertEquals(photos.size, analysis.pending()?.left)
            assertEquals(Progress(photos.size, photos.size, false), progress(analysis))

            var asked = 0
            analysis.slice { asked++ < 1 }
            assertEquals(Progress(photos.size - 1, photos.size, false), progress(analysis))
            assertEquals(photos.size - 1, analysis.pending()?.left)

            asked = 0
            analysis.slice { asked++ < photos.size - 1 }
            assertEquals(Progress(photos.size, photos.size, true), progress(analysis))
        }

    private fun progress(analysis: Analysis) = Analysis.progress(analysis.counts.now(), AnalysisKind.Faces)

    @Test
    fun `a slice that keeps photos and then finds nothing left says it settled`() =
        runTest {
            val analysis = library().analysis(batch = 1)

            analysis.slice { true }

            val saved = analysis.saved.value
            assertTrue(saved.settled && saved.batches > 0, "$saved")
        }

    @Test
    fun `a run of saves costs the pass counts one query, which ends on the latest`() =
        // Real time: the pacing is a delay, which a test dispatcher would skip.
        runBlocking {
            val h = library()
            val analysis = h.analysis()
            val seen = CopyOnWriteArrayList<Map<PassId, PassCount>>()
            val watching =
                launch(Dispatchers.Default) {
                    analysis.counts.changes(Duration.ofSeconds(2)).collect {
                        seen +=
                            it
                    }
                }
            while (seen.isEmpty()) delay(10)

            analysis.slice { true }
            delay(3_000)
            watching.cancel()

            assertEquals(listOf(seen.first(), analysis.counts.now()), seen)
        }

    @Test
    fun `the medium finder runs only where the first pass found a face`() =
        runTest {
            val h = refining()
            val runtime =
                seeing(
                    ("scrfd-500m" to "a.jpg") to Detection(listOf(middle), 0.9f),
                    ("scrfd-500m" to "b.jpg") to Detection(emptyList(), 0.1f),
                    ("scrfd-500m" to "c.jpg") to Detection(emptyList(), 0f),
                )

            h.analysis(runtime, h.named()).slice { true }

            assertEquals(listOf("scrfd-2.5g" to "a.jpg"), runtime.ranOn().filter { it.first == "scrfd-2.5g" })
        }

    @Test
    fun `a photo with no face but a candidate of 0·3 goes to the medium finder, which finds it`() =
        runTest {
            val h = refining()
            val runtime =
                seeing(
                    ("scrfd-500m" to "a.jpg") to Detection(emptyList(), 0.3f),
                    ("scrfd-2.5g" to "a.jpg") to Detection(listOf(middle), 0.6f),
                )

            h.analysis(runtime, h.named()).slice { true }

            assertEquals(1, h.facesOf(h.contentKey("a.jpg")).size)
        }

    @Test
    fun `the medium finder keeps the IDs of the faces it finds again`() =
        runTest {
            val h = refining(addOn = false)
            val near = fakeFace(0.27f, 0.27f, 0.77f, 0.77f)
            val extra = fakeFace(0.05f, 0.05f, 0.15f, 0.15f)
            val runtime =
                seeing(
                    ("scrfd-500m" to "a.jpg") to Detection(listOf(middle), 0.9f),
                    ("scrfd-2.5g" to "a.jpg") to Detection(listOf(near, extra), 0.9f),
                )
            h.analysis(runtime, h.named()).slice { true }
            val first = h.store.faceRows().map { it.id }

            h.models.installFake(fakeCatalog().finderAddOn)
            h.analysis(runtime, h.named()).slice { true }

            val after = h.store.faceRows().map { it.id }
            assertEquals(2, after.size)
            assertTrue(first.single() in after)
        }

    @Test
    fun `a first pass bump keeps the extra faces of the medium finder on a gated photo`() =
        runTest {
            val h = refining()
            val extra = fakeFace(0.05f, 0.05f, 0.15f, 0.15f)
            val script =
                arrayOf(
                    ("scrfd-500m" to "a.jpg") to Detection(listOf(middle), 0.9f),
                    ("scrfd-2.5g" to "a.jpg") to Detection(listOf(middle, extra), 0.9f),
                )
            h.analysis(seeing(*script), h.named()).slice { true }
            val bumped = fakeCatalog(facesVersion = Analysis.FACES_VERSION + 1)
            val runtime = seeing(*script)

            // Stopped after the first pass has been over every photo.
            h.analysis(runtime, h.named(), plans = bumped).slice { runtime.ran.size < photos.size }

            assertEquals(photos.size, runtime.ran.size)
            assertEquals(2, h.facesOf(h.contentKey("a.jpg")).size)
        }

    @Test
    fun `a stop in the middle of a batch leaves those photos due for that pass only`() =
        runTest {
            val h = refining()
            var allowed = photos.size + 1
            h.analysis(FakeRuntime()).slice { allowed-- > 0 }
            val runtime = FakeRuntime()

            assertEquals(photos.size - 1, h.analysis(runtime).pending()?.left)
            h.analysis(runtime).slice { true }

            assertEquals(List(photos.size - 1) { "scrfd-2.5g" }, runtime.ran.map { it.first.name })
        }

    @Test
    fun `a medium finder that won't load leaves the first pass and People as they were`() =
        runTest {
            val h = refining()
            val heard = mutableListOf<String>()
            val runtime = FakeRuntime().apply { broken = { it.name == "scrfd-2.5g" } }

            assertEquals(
                Pipeline.Slice.Done,
                h.analysis(runtime, unloadable = { pack, _ -> heard += pack.id }).slice { true },
            )

            assertEquals(listOf(fakeCatalog().finderAddOn.id), heard)
            assertTrue(h.keys().all { h.facesOf(it).size == 1 })
            assertIs<Models.State.On>(h.models.state(Component.People))
        }

    @Test
    fun `a first pass rewriting faces after the medium finder left makes it due again when it returns`() =
        runTest {
            val h = refining()
            val extra = fakeFace(0.05f, 0.05f, 0.15f, 0.15f)
            val script =
                arrayOf(
                    ("scrfd-500m" to "a.jpg") to Detection(listOf(middle), 0.9f),
                    ("scrfd-2.5g" to "a.jpg") to Detection(listOf(middle, extra), 0.9f),
                )
            h.analysis(seeing(*script), h.named()).slice { true }
            val addOn = fakeCatalog().finderAddOn
            (h.models.state(addOn) as Models.State.On).files.values.forEach { it.delete() }
            val bumped = fakeCatalog(facesVersion = Analysis.FACES_VERSION + 1)

            h.analysis(seeing(*script), h.named(), plans = bumped).slice { true }
            assertEquals(1, h.facesOf(h.contentKey("a.jpg")).size)
            h.models.installFake(addOn)
            val back = seeing(*script)
            h.analysis(back, h.named(), plans = bumped).slice { true }

            assertEquals(2, h.facesOf(h.contentKey("a.jpg")).size)
        }

    @Test
    fun `a first pass bump still updates faces on a photo the medium finder failed on`() =
        runTest {
            val h = refining()
            val broken = fakeFace(0.25f, 0.25f, 0.75f, 0.75f, score = Float.NaN)
            val extra = fakeFace(0.05f, 0.05f, 0.15f, 0.15f)
            h
                .analysis(
                    seeing(
                        ("scrfd-500m" to "a.jpg") to Detection(listOf(middle), 0.9f),
                        ("scrfd-2.5g" to "a.jpg") to Detection(listOf(broken), 0.9f),
                    ),
                    h.named(),
                ).slice { true }
            val bumped = fakeCatalog(facesVersion = Analysis.FACES_VERSION + 1)

            h
                .analysis(
                    seeing(
                        ("scrfd-500m" to "a.jpg") to Detection(listOf(middle, extra), 0.9f),
                        ("scrfd-2.5g" to "a.jpg") to Detection(listOf(broken), 0.9f),
                    ),
                    h.named(),
                    plans = bumped,
                ).slice { true }

            assertEquals(2, h.facesOf(h.contentKey("a.jpg")).size)
        }

    @Test
    fun `a face-set write makes the photo due for compare`() =
        runTest {
            val h = refining(addOn = false).apply { models.installFake(fakeCatalog().comparerAddOn) }
            h.analysis(mode = PeopleMode.MostAccurate).slice { true }
            assertEquals(emptyMap(), h.analysis(mode = PeopleMode.MostAccurate).left())

            h.models.installFake(fakeCatalog().finderAddOn)
            val runtime = FakeRuntime()
            // Stopped once the medium finder has restated every photo's faces.
            h.analysis(runtime, mode = PeopleMode.MostAccurate).slice { runtime.ran.size < photos.size }

            assertEquals(mapOf(PassId.Compare to photos.size), h.analysis(mode = PeopleMode.MostAccurate).left())
        }

    @Test
    fun `a photo the medium finder failed on is due for compare on the first pass's faces`() =
        runTest {
            val h = refining().apply { models.installFake(fakeCatalog().comparerAddOn) }
            val broken = fakeFace(0.25f, 0.25f, 0.75f, 0.75f, score = Float.NaN)
            h
                .analysis(
                    seeing(
                        ("scrfd-500m" to "a.jpg") to Detection(listOf(middle), 0.9f),
                        ("scrfd-2.5g" to "a.jpg") to Detection(listOf(broken), 0.9f),
                    ),
                    h.named(),
                ).slice { true }
            val accurate = h.analysis(mode = PeopleMode.MostAccurate)
            accurate.pending()

            assertEquals(mapOf(PassId.Compare to 1), accurate.left())
        }

    @Test
    fun `a photo whose refining finder failed after it found faces is due for compare on them`() =
        runTest {
            val h = refining()
            val unsure = ("scrfd-500m" to "a.jpg") to Detection(emptyList(), 0.9f)
            h.analysis(seeing(unsure, ("scrfd-2.5g" to "a.jpg") to Detection(listOf(middle), 0.9f)), h.named()).slice {
                true
            }
            h.models.installFake(fakeCatalog().comparerAddOn)
            val broken = fakeFace(0.25f, 0.25f, 0.75f, 0.75f, score = Float.NaN)
            val bumped = fakeCatalog(refineVersion = Analysis.FACES_VERSION + 1)
            val runtime = seeing(unsure, ("scrfd-2.5g" to "a.jpg") to Detection(listOf(broken), 0.9f))

            // Stopped once the refining finder has failed, before anything else runs.
            h
                .analysis(
                    runtime,
                    h.named(),
                    plans = bumped,
                    mode = PeopleMode.MostAccurate,
                ).slice { runtime.ran.isEmpty() }

            assertEquals(mapOf(PassId.Compare to 1), h.analysis(plans = bumped, mode = PeopleMode.MostAccurate).left())
        }

    @Test
    fun `compare's vectors of faces restated meanwhile are not kept`() =
        runTest {
            val h = refining(addOn = false).apply { models.installFake(fakeCatalog().comparerAddOn) }
            h.analysis(mode = PeopleMode.MostAccurate).slice { true }
            val key = h.contentKey("a.jpg")
            val passes = fakeCatalog().plan(Component.People, PeopleMode.MostAccurate).passes
            val find = passes.filterIsInstance<Pass.Find>().first()
            val compare = passes.filterIsInstance<Pass.Compare>().single()
            val face = h.facesOf(key).single()

            fun vectors(points: Map<Long, List<Int>>) =
                DerivedStore.Record(
                    key,
                    PassId.Compare,
                    compare.derivation,
                    DerivedStore.Result.Vectors(
                        compare.comparer.key,
                        points,
                        points.mapValues { DerivedStore.Embedded(face.vector, 1f) },
                    ),
                )
            val before = h.store.points(key)

            val moved = face.copy(keypoints = face.keypoints.map { it + 1 })
            h.store.record(
                listOf(
                    DerivedStore.Record(
                        key,
                        PassId.Faces,
                        find.derivation,
                        DerivedStore.Result.Faces(listOf(moved), 0.9f, find.finder.key, find.comparer.key),
                    ),
                ),
            )

            assertEquals(0, h.store.record(listOf(vectors(before))))
            assertEquals(1, h.store.record(listOf(vectors(h.store.points(key)))))
        }

    private fun phone(memory: () -> Memory) =
        object : PhoneLoad {
            override fun memory() = memory()

            override fun hot() = false
        }

    @Test
    fun `low memory between photos closes every port before the next photo, and the stage waits`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakeCatalog().packFor(Component.People))
            var low = false
            val runtime = FakeRuntime().apply { sees = { _, _ -> null.also { low = true } } }
            val analysis = h.analysis(runtime, phone = phone { Memory(low, Long.MAX_VALUE) })

            assertEquals(Pipeline.Slice.Waiting(Wait.Memory), analysis.slice { true })

            assertEquals(1, runtime.detected)
            assertEquals(setOf("scrfd-500m", "arcface-mbf"), runtime.closed.map { it.name }.toSet())
        }

    @Test
    fun `memory still short after a rest rests longer`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakeCatalog().packFor(Component.People))
            val analysis = h.analysis(phone = phone { Memory(low = true, Long.MAX_VALUE) })

            analysis.slice { true }
            h.clock.advance(Analysis.REST)
            analysis.slice { true }

            assertEquals(h.clock.instant().plus(Analysis.REST.multipliedBy(2)), analysis.later())
        }

    @Test
    fun `the open app's run shows the memory analysis's job is waiting for`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakeCatalog().packFor(Component.People))
            val analysis = h.analysis(phone = phone { Memory(low = true, Long.MAX_VALUE) })
            val rules =
                Rules(
                    paused = false,
                    pausedUntil = null,
                    onMobile = emptySet(),
                    power = mapOf(StageId.Analysis to Power.Charging),
                )
            val conditions =
                Conditions(
                    signedIn = true,
                    online = true,
                    metered = false,
                    power = Power.Charging,
                    storageLow = false,
                    budgetLeft = 0,
                    budgetResetsAt = h.clock.instant(),
                )
            val pipeline =
                Pipeline(
                    listOf(analysis),
                    LaneState(StageId.Analysis.lane),
                    testContext({ rules }, { conditions }),
                    h.clock,
                )

            pipeline.run(Instant.MAX, systemJob = true)
            pipeline.run(Instant.MAX, appRun = true)

            val (shown) = pipeline.status.value.stages
            assertEquals(Wait.Memory, shown.waiting)
        }

    @Test
    fun `a slice stopped with work left keeps its models open until the pipeline moves on`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakeCatalog().packFor(Component.People))
            val runtime = FakeRuntime()
            val analysis = h.analysis(runtime)
            var photosLeft = 1

            assertEquals(Pipeline.Slice.More, analysis.slice { photosLeft-- > 0 })
            assertEquals(emptyList(), runtime.closed)

            analysis.movedOn()
            assertEquals(setOf("scrfd-500m", "arcface-mbf"), runtime.closed.map { it.name }.toSet())
        }

    @Test
    fun `the next slice reuses the models a stopped slice kept open`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakeCatalog().packFor(Component.People))
            val runtime = FakeRuntime()
            val analysis = h.analysis(runtime)
            var photosLeft = 1
            analysis.slice { photosLeft-- > 0 }

            photosLeft = 1
            analysis.slice { photosLeft-- > 0 }

            assertEquals(emptyList(), runtime.closed)
        }

    @Test
    fun `memory asked back during a slice closes its models as it ends`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakeCatalog().packFor(Component.People))
            val runtime = FakeRuntime()
            val analysis = h.analysis(runtime)
            var photosLeft = 1

            analysis.slice { (photosLeft-- > 0).also { if (!it) analysis.release() } }

            assertEquals(setOf("scrfd-500m", "arcface-mbf"), runtime.closed.map { it.name }.toSet())
        }

    @Test
    fun `once a pass's models are loaded, headroom just above the margin keeps going`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakeCatalog().packFor(Component.People))
            val need =
                fakeCatalog()
                    .plan(Component.People, PeopleMode.Standard)
                    .passes
                    .first()
                    .sessionBytes
            var reads = 0
            // Room to load the models at the first photo; afterwards only the margin, as they are already out of it.
            val phone =
                phone {
                    Memory(
                        false,
                        if (reads++ ==
                            0
                        ) {
                            need + Analysis.MEMORY_MARGIN
                        } else {
                            Analysis.MEMORY_MARGIN + 1
                        },
                    )
                }

            assertEquals(Pipeline.Slice.Done, h.analysis(phone = phone).slice { true })
            assertTrue(photos.all { h.facesOf(h.contentKey(it)).size == 1 })
        }
}

internal fun Analysis.left(): Map<PassId, Int> = counts.now().filterValues { it.left > 0 }.mapValues { it.value.left }
