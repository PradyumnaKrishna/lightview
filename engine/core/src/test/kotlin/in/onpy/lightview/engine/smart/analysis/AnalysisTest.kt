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
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakePixelDecoder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.SimulatedModelCrash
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
            Component.entries.forEach { models.installFake(fakePlans().packFor(it)) }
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
            models.installFake(fakePlans().packFor(Component.PhotoSearch))
        }

    private fun imagePass(plans: AnalysisPlans = fakePlans()) =
        plans.plan(Component.PhotoSearch).passes.single() as Pass.Encode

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
    fun `results kept from before are put back, and only the photos without any are analysed`() =
        runTest {
            val h = searching()
            var asked = 0
            h.analysis().slice { asked++ < 1 }
            h.catalog.db.analysisQueries
                .clearAnalysisState()
            val runtime = FakeRuntime()

            h.analysis(runtime, batch = 1).slice { true }

            assertEquals(photos.size - 1, runtime.encoded)
            assertNull(h.analysis().pending())
        }

    @Test
    fun `a photo that leaves the library during a slice isn't analysed`() =
        runTest {
            val h = searching()
            val runtime = FakeRuntime()
            var asked = 0

            // The oldest goes once the first photo is done, after what is due was read.
            h.analysis(runtime, batch = 1).slice {
                if (asked++ == 1) {
                    val oldest =
                        h.catalog.db.sourceObjectQueries
                            .knownAt(h.catalog.sourceId, "a.jpg")
                            .executeAsOne()
                    h.catalog.db.assetQueries
                        .deleteOfObjects(listOf(oldest.id))
                }
                true
            }

            assertEquals(photos.size - 1, runtime.encoded)
        }

    @Test
    fun `a new image set is read only once every photo has it`() =
        runTest {
            val h = searching()
            h.analysis().slice { true }
            val bumped = fakePlans(imageVersion = Analysis.IMAGE_VERSION + 1)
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
            val bumped = fakePlans(facesVersion = Analysis.FACES_VERSION + 1)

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
            val bumped = fakePlans(facesVersion = Analysis.FACES_VERSION + 1)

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
            h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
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
            val file =
                (
                    h.models.state(
                        fakePlans().packFor(Component.People),
                    ) as Models.State.On
                ).files.getValue(Role.FaceDetector)
            file.writeBytes(file.readBytes().reversedArray())

            h.analysis(FakeRuntime().apply { broken = { it.role == Role.FaceDetector } }).slice { true }

            assertIs<Models.State.Broken>(h.models.state(fakePlans().packFor(Component.People)))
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
        h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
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

    private fun phone(memory: () -> Memory) =
        object : PhoneLoad {
            override fun memory() = memory()

            override fun hot() = false
        }

    @Test
    fun `low memory between photos closes every port before the next photo, and the stage waits`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakePlans().packFor(Component.People))
            var low = false
            val runtime = FakeRuntime().apply { sees = { _, _ -> null.also { low = true } } }
            val analysis = h.analysis(runtime, phone = phone { Memory(low, Long.MAX_VALUE) })

            assertEquals(Pipeline.Slice.Waiting(Wait.Memory), analysis.slice { true })

            assertEquals(1, runtime.detected)
            assertEquals(setOf("face_detector", "face_recognizer"), runtime.closed.map { it.name }.toSet())
        }

    @Test
    fun `memory still short after a rest rests longer`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakePlans().packFor(Component.People))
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
            h.models.installFake(fakePlans().packFor(Component.People))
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
            h.models.installFake(fakePlans().packFor(Component.People))
            val runtime = FakeRuntime()
            val analysis = h.analysis(runtime)
            var photosLeft = 1

            assertEquals(Pipeline.Slice.More, analysis.slice { photosLeft-- > 0 })
            assertEquals(emptyList(), runtime.closed)

            analysis.movedOn()
            assertEquals(setOf("face_detector", "face_recognizer"), runtime.closed.map { it.name }.toSet())
        }

    @Test
    fun `the next slice reuses the models a stopped slice kept open`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakePlans().packFor(Component.People))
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
            h.models.installFake(fakePlans().packFor(Component.People))
            val runtime = FakeRuntime()
            val analysis = h.analysis(runtime)
            var photosLeft = 1

            analysis.slice { (photosLeft-- > 0).also { if (!it) analysis.release() } }

            assertEquals(setOf("face_detector", "face_recognizer"), runtime.closed.map { it.name }.toSet())
        }

    @Test
    fun `once a pass's models are loaded, headroom just above the margin keeps going`() =
        runTest {
            val h = PipelineHarness().apply { indexed(*photos) }
            h.models.installFake(fakePlans().packFor(Component.People))
            val need =
                fakePlans()
                    .plan(Component.People)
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
