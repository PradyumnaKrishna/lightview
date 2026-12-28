// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.NoFaceImages
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.models.AnalysisKind
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakePixelDecoder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.smart.FaceImages
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class RegroupTest {
    @Test
    fun `faces changing every 10 s with the app in front regroup at most once a minute, at once when a run settles`() =
        runTest {
            val saved = MutableStateFlow(Analysis.Saved(0, settled = false))
            val regrouped = regroupsWhileFacesChange(inFront = true, saved, changes = 18)
            val paced = regrouped.at.toList()
            saved.value = Analysis.Saved(1, settled = true)
            runCurrent()

            assertSpaced(paced, 1.minutes)
            assertEquals(testScheduler.currentTime, regrouped.at.last())
        }

    @Test
    fun `faces changing every 10 s away from the app regroup at most once in five minutes`() =
        runTest { assertSpaced(regroupsWhileFacesChange(inFront = false, changes = 66).at, 5.minutes) }

    @Test
    fun `shown emits review question count after regroup even when the mirror did not change`() =
        runTest {
            val h = analysedLibraryWithQuestion()
            // Warm restart: catalog mirror already holds the final rows, while the new People instance starts cold.
            val restarted = People(h.store, h.catalog.db, h.choices.people, fakePlans(), NoFaceImages)
            restarted.start(
                FakeWorkRequests(inFront = true),
                testScheduler.timeSource,
                MutableStateFlow(Analysis.Saved(0, settled = false)),
                h.coverLooks(),
                backgroundScope,
                StandardTestDispatcher(testScheduler),
            )
            val seen = mutableListOf<PeopleShown>()
            val collectJob = backgroundScope.launch { restarted.shown().collect { seen += it } }
            runCurrent()
            assertEquals(0, seen.last().questionCount)

            advanceTimeBy(10.seconds)
            runCurrent()
            collectJob.cancel()

            assertTrue(seen.last().questionCount > 0, "expected questionCount > 0 after regroup, saw $seen")
        }

    @Test
    fun `regroup pre-cuts missing cover crops and skips already cached ones`() =
        runTest {
            val h = analysedLibraryWithQuestion()
            val crops = RecordingFaceImages()
            val saved = MutableStateFlow(Analysis.Saved(0, settled = false))
            val people = People(h.store, h.catalog.db, h.choices.people, fakePlans(), crops)
            people.start(
                FakeWorkRequests(inFront = true),
                testScheduler.timeSource,
                saved,
                h.coverLooks(),
                backgroundScope,
                StandardTestDispatcher(testScheduler),
            )

            advanceTimeBy(10.seconds)
            runCurrent()
            val afterFirst = crops.cropped.size
            assertTrue(afterFirst >= 2, "expected cover crops pre-cut on regroup, got ${crops.cropped}")

            saved.value = Analysis.Saved(1, settled = true)
            runCurrent()
            assertEquals(afterFirst, crops.cropped.size)
        }

    @Test
    fun `started people shares one read model across subscribers`() =
        runTest {
            val h = analysedLibraryWithQuestion()
            val people = People(h.store, h.catalog.db, h.choices.people, fakePlans(), NoFaceImages)
            people.start(
                FakeWorkRequests(inFront = true),
                testScheduler.timeSource,
                MutableStateFlow(Analysis.Saved(0, settled = false)),
                h.coverLooks(),
                backgroundScope,
                StandardTestDispatcher(testScheduler),
            )
            advanceTimeBy(10.seconds)
            runCurrent()

            val first = people.shown().first()
            val second = people.shown().first()

            assertSame(first, second)
            assertTrue(first.questionCount > 0)
        }

    @Test
    fun `faces are looked at closer once, a round at a time, unless the phone is hot`() =
        runTest {
            val h = analysedLibraryWithQuestion()
            val refresh = h.people.regrouping
            val hot =
                object : PhoneLoad by PhoneLoad.Idle {
                    override fun hot() = true
                }

            assertFalse(refresh.lookCloser(h.coverLooks(phone = hot)) { true })
            assertTrue(
                h.store.looks
                    .all()
                    .isEmpty(),
            )

            assertTrue(refresh.lookCloser(h.coverLooks()) { true })
            assertEquals(
                h.store.faceCount(),
                h.store.looks
                    .all()
                    .size,
            )
            assertFalse(refresh.lookCloser(h.coverLooks()) { true }, "nothing is left to look at")
        }

    @Test
    fun `covers a closer look finds are taken after a choice undone before the regroup`() =
        runTest {
            val h = analysedLibraryWithQuestion()
            val group = h.peopleList().first()
            val asha = assertIs<People.Undoable.Done>(h.people.commands.rename(group.id, DisplayName.parse("Asha"))).id
            h.regrouped()
            val chosen = h.people.commands.setCover(asha, FaceKey.parse(group.cover.key)!!)
            h.people.commands.undo(assertIs<People.Undoable.Done>(chosen).undo)
            h.regrouped()

            assertTrue(h.people.regrouping.lookCloser(h.coverLooks()) { true })
        }

    private suspend fun analysedLibraryWithQuestion(): PipelineHarness {
        val h = PipelineHarness()
        val fake = FakeFaces(seed = 7)
        val decoder = FakePixelDecoder(side = 256)
        val aPhotos = (0 until 8).map { "a$it.jpg" }
        val bPhotos = (0 until 8).map { "b$it.jpg" }
        h.indexed(*(aPhotos + bPhotos).toTypedArray())
        // FakeCodec writes identical 100-byte masters, so give each photo its own bytes for FakePixelDecoder.
        (aPhotos + bPhotos).forEach { h.files.master(h.contentKey(it)).writeBytes(it.toByteArray()) }
        h.models.installFake(fakePlans().packFor(Component.People))
        val a = FloatArray(FakeFaces.DIMENSION).also { it[0] = 1f }
        val borderline =
            FloatArray(FakeFaces.DIMENSION).also {
                it[0] = 0.42f
                it[1] = 0.9075f
            }
        var id = 0L
        val who =
            aPhotos.associateWith { fake.face(++id, a, spread = 0.01f) } +
                bPhotos.associateWith { fake.face(++id, borderline, spread = 0.01f) }
        val runtime = FakeRuntime().apply { faceIn = h.faces(decoder, who) }
        h.analysis(runtime, decoder).slice { true }
        h.regrouped()
        val group = h.peopleList().first().id
        h.people.commands.rename(group, DisplayName.parse("Asha"))
        h.regrouped()
        assertTrue(h.people.questions().isNotEmpty(), "fixture must produce a review question")
        return h
    }

    @Test
    fun `a cover precut failure does not stop regrouping from committing`() =
        runTest {
            val h = analysedLibraryWithQuestion()
            val failing =
                object : FaceImages {
                    var attempts = 0

                    override fun cached(face: FaceKey, contentKey: String): File? = null

                    override fun crop(face: FaceKey, contentKey: String, phoneId: Long?): File {
                        attempts++
                        throw RuntimeException("corrupt phone photo")
                    }

                    override fun prune(faces: Collection<String>) {}
                }
            val people = People(h.store, h.catalog.db, h.choices.people, fakePlans(), failing)
            people.start(
                FakeWorkRequests(inFront = true),
                testScheduler.timeSource,
                MutableStateFlow(Analysis.Saved(0, settled = false)),
                h.coverLooks(),
                backgroundScope,
                StandardTestDispatcher(testScheduler),
            )
            advanceTimeBy(10.seconds)
            runCurrent()

            val shown = people.shown().first()
            assertTrue(shown.people.isNotEmpty())
            assertTrue(shown.questionCount > 0)
            assertTrue(failing.attempts >= 2)
        }

    private class RecordingFaceImages : FaceImages {
        val cropped = mutableListOf<FaceKey>()
        private val files = mutableMapOf<Pair<FaceKey, String>, File>()

        override fun cached(face: FaceKey, contentKey: String): File? = files[face to contentKey]

        override fun crop(face: FaceKey, contentKey: String, phoneId: Long?): File {
            cropped += face
            return File("fake-${cropped.size}.jpg").also { files[face to contentKey] = it }
        }

        override fun prune(faces: Collection<String>) {}
    }

    private suspend fun TestScope.regroupsWhileFacesChange(
        inFront: Boolean,
        saved: Flow<Analysis.Saved> = MutableStateFlow(Analysis.Saved(0, settled = false)),
        changes: Int,
    ): Regrouped {
        val h = PipelineHarness()
        val regrouped = Regrouped { testScheduler.currentTime }
        People(h.store, h.catalog.db, h.choices.people, fakePlans(), regrouped)
            .start(
                FakeWorkRequests(inFront),
                testScheduler.timeSource,
                saved,
                h.coverLooks(),
                backgroundScope,
                StandardTestDispatcher(testScheduler),
            )
        repeat(changes) {
            delay(10.seconds)
            // Forgetting faces moves the store's facesChanges, as analysis adding faces does.
            h.store.forget(AnalysisKind.Faces)
        }
        return regrouped
    }

    private fun assertSpaced(at: List<Long>, gap: Duration) {
        val gaps = at.zipWithNext { a, b -> b - a }
        assertTrue(gaps.isNotEmpty() && gaps.all { it >= gap.inWholeMilliseconds }, "regrouped at $at")
    }

    // People prunes the crops after each regroup that wrote groups, so the calls count those regroups.
    private class Regrouped(private val now: () -> Long) : FaceImages by NoFaceImages {
        val at = mutableListOf<Long>()

        override fun prune(faces: Collection<String>) {
            at += now()
        }
    }
}
