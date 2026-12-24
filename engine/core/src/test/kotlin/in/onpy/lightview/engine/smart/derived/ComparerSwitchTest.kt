// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived

import `in`.onpy.lightview.engine.NoFaceImages
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.library.scan.skipFolder
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.fakeModelBytes
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.models.sha256
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.AnalysisPlans
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import `in`.onpy.lightview.engine.smart.analysis.Pass
import `in`.onpy.lightview.engine.smart.analysis.PassId
import `in`.onpy.lightview.engine.smart.analysis.Plan
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.test.runTest
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class ComparerSwitchTest {
    private val fake = FakeFaces()
    private val basePlans = fakePlans()
    private val first = basePlans.packFor(Component.People).model(Role.FaceEmbedder)
    private val firstPack = basePlans.packFor(Component.People)
    private val finder = firstPack.model(Role.FaceDetector)
    private val secondPack =
        run {
            val bytes = fakeModelBytes("face_recognizer_v2.onnx")
            val sha = sha256(bytes)
            val model =
                Model(
                    Role.FaceEmbedder,
                    first.name,
                    "face_recognizer_v2.onnx",
                    sha,
                    bytes.size.toLong(),
                    first.image,
                    first.sessionBytes,
                )
            val models = listOf(finder, model)
            ModelPack(
                id = "people-next",
                version = 2,
                component = Component.People,
                downloads =
                    models.map {
                        ModelPack.Download(
                            "https://huggingface.co/fake/${it.file}",
                            it.sha256,
                            it.bytes,
                            it.file,
                        )
                    },
                models = models,
                licence = firstPack.licence,
            )
        }
    private val second = secondPack.model(Role.FaceEmbedder)
    private val upgradedPlans =
        AnalysisPlans(
            ModelCatalog(listOf(secondPack) + basePlans.catalog.packs),
            listOf(
                Plan(
                    Component.People,
                    listOf(Pass.Find(PassId.Faces, 10, Analysis.FACES_VERSION, finder, second)),
                    second,
                ),
                basePlans.plan(Component.PhotoSearch),
            ),
        )

    /** What the second comparer gives every face: one person, whoever the first says it is. */
    private val alike = fake.person().let { v -> FloatArray(v.size) { v[it] * 33f } }

    private class Analysed(val h: PipelineHarness, val runtime: FakeRuntime, val decoder: PixelDecoder)

    private suspend fun library(of: Map<String, Int>): Analysed {
        val h = PipelineHarness(plans = upgradedPlans)
        val people = of.flatMap { (who, count) -> (0 until count).map { "$who$it.jpg" to who } }
        val photos = people.map { it.first }
        h.indexed(*photos.toTypedArray())
        // The harness's masters share their bytes: each photo's pixels are made from its name instead.
        val decoder =
            PixelDecoder { master, _ ->
                photos.firstOrNull { h.files.master(h.contentKey(it)) == master }?.let { photo ->
                    val digest = MessageDigest.getInstance("SHA-256").digest(photo.toByteArray())
                    Pixels(256, 256, ByteArray(256 * 256 * 3) { digest[it % digest.size] })
                }
            }
        h.models.installFake(firstPack)
        val centres = of.keys.associateWith { fake.person() }
        var id = 0L
        val who = people.associate { (photo, person) -> photo to fake.face(++id, centres.getValue(person)) }
        val runtime =
            FakeRuntime().apply {
                faceIn = h.faces(decoder, who)
                embeds = { model, _ -> alike.takeIf { model.sha256 == second.sha256 } }
            }
        h.analysis(runtime, decoder, plans = basePlans).slice { true }
        h.regrouped()
        h.models.installFake(secondPack)
        return Analysed(h, runtime, decoder)
    }

    private suspend fun Analysed.compare(faces: Int? = null) {
        val stop = faces?.let { runtime.embedCalls.size + it }
        val analysis = h.analysis(runtime, decoder, plans = upgradedPlans)
        analysis.slice { stop == null || runtime.embedCalls.size < stop }
    }

    @Test
    fun `a library half-way through compare groups with the first comparer only`() =
        runTest {
            val lib = library(mapOf("a" to 4, "b" to 4))

            lib.compare(faces = 4)
            lib.h.regrouped()

            assertEquals(listOf(4, 4), lib.h.peopleList().map { it.photos })
        }

    @Test
    fun `the switch to a comparer is all or nothing, and comes once every photo is re-analysed`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            lib.compare(faces = 2)

            assertFalse(lib.h.store.switchComparer(second.key))
            assertEquals(first.key, lib.h.store.activeComparer())

            lib.compare()

            assertEquals(second.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a photo set aside doesn't hold back the switch`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            val attempts = WorkAttempts(lib.h.catalog.db, lib.h.clock)
            val asset = checkNotNull(lib.h.catalog.assetAt("a3.jpg")).id
            repeat(attempts.maxAttempts) {
                attempts.begin(StageId.Analysis, lib.h.contentKey("a3.jpg"), asset)
                attempts.closeInterrupted()
            }

            lib.compare()

            assertEquals(second.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a missing photo doesn't hold back the switch`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            // The last photo: the decoder looks up the content key of every photo before it.
            lib.h.source.remove("a3.jpg")
            lib.h.list()

            lib.compare()

            assertEquals(second.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a photo in a hidden folder doesn't hold back the switch`() =
        runTest {
            val lib = library(mapOf("a" to 4, "trip/a" to 1))
            with(lib.h.catalog) { db.skipFolder(sourceId, "trip", skipped = true) }

            lib.compare()

            assertEquals(second.key, lib.h.store.activeComparer())
        }

    @Test
    fun `an archived photo doesn't hold back the switch`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            val asset = checkNotNull(lib.h.catalog.assetAt("a3.jpg")).id
            val fingerprint =
                checkNotNull(
                    lib.h.catalog.db.assetMetadataQueries
                        .fingerprintsOf(listOf(asset))
                        .executeAsOne()
                        .fingerprint,
                )
            lib.h.choices.marks
                .mark(setOf(Fingerprint(fingerprint)), Mark.Archived, true)

            lib.compare()

            assertEquals(second.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a photo of a removed folder doesn't hold back the switch`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            with(lib.h.catalog.db) {
                val gone = sourceObjectQueries.knownAt(lib.h.catalog.sourceId, "a3.jpg").executeAsOne().id
                assetQueries.deleteOfObjects(listOf(gone))
                sourceObjectQueries.deleteAll(listOf(gone))
            }

            lib.compare()

            assertEquals(second.key, lib.h.store.activeComparer())
        }

    @Test
    fun `an edited photo doesn't hold back the switch, and is grouped again`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            lib.h.source.put("a3.jpg", testJpeg("2025:07:20 10:00:00") + ByteArray(1))
            lib.h.list()
            lib.h.readDetails()
            lib.h.fetchPreviews()

            lib.compare()
            lib.h.regrouped()

            assertEquals(listOf(4), lib.h.peopleList().map { it.photos })
            assertEquals(second.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a catalog rebuilt as far as listing doesn't make the switch`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            lib.compare(faces = 2)
            val rebuilt = lib.h.rebuilt()
            rebuilt.list()
            rebuilt.store.mirror()

            rebuilt.analysis(lib.runtime, lib.decoder, plans = upgradedPlans).pending()

            assertEquals(first.key, rebuilt.store.activeComparer())
        }

    @Test
    fun `a complete comparer lacking most faces stays active`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            listOf("a1.jpg", "a2.jpg", "a3.jpg").forEach(lib.h.source::remove)
            lib.h.list()
            lib.compare()

            lib.h.store.switchComparer(second.key, first.key)
            lib.h.store.switchComparer(second.key, first.key)

            assertEquals(second.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a comparer whose file has another hash uses the default profile`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            val hash = "0".repeat(64)
            val rehashed =
                AnalysisPlans(
                    ModelCatalog(
                        basePlans.catalog.packs.map { pack ->
                            pack.copy(
                                downloads =
                                    pack.downloads.map {
                                        if (it.file == first.file) it.copy(sha256 = hash) else it
                                    },
                                models = pack.models.map { if (it == first) it.copy(sha256 = hash) else it },
                            )
                        },
                    ),
                    emptyList(),
                )

            People(lib.h.store, lib.h.catalog.db, lib.h.choices.people, rehashed, NoFaceImages).regrouping.refresh()

            assertEquals(listOf(4), lib.h.peopleList().map { it.photos })
        }

    @Test
    fun `a named person keeps every confirmed face across a comparer switch`() =
        runTest {
            val lib = library(mapOf("a" to 8))
            val h = lib.h
            val asha =
                assertIs<People.Undoable.Done>(
                    h.people.commands.rename(h.peopleList().single().id, DisplayName.parse("Asha")),
                ).id

            lib.compare()
            h.regrouped()

            assertEquals(8, h.peopleList().single { it.id == asha }.photos)
        }
}
