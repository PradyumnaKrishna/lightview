// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.timeline.Library
import `in`.onpy.lightview.engine.data.choices.DisplayName
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.ModelFetcher
import `in`.onpy.lightview.engine.models.ModelPack
import `in`.onpy.lightview.engine.models.Models
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.comparerAddOn
import `in`.onpy.lightview.engine.models.fakeCatalog
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.models.sha256
import `in`.onpy.lightview.engine.smart.SmartFeatures
import `in`.onpy.lightview.engine.smart.analysis.Analysis
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.WorkAttempts
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class ComparerSwitchTest {
    private val fake = FakeFaces()
    private val mbf = fakeCatalog().packFor(Component.People).model(Role.FaceEmbedder)
    private val r50 = fakeCatalog().comparerAddOn.models.single()

    /** What the second comparer gives every face: one person, whoever the first says it is. */
    private val alike = fake.person().let { v -> FloatArray(v.size) { v[it] * 30f } }

    private class Analysed(
        val h: PipelineHarness,
        val library: Library,
        val runtime: FakeRuntime,
        val decoder: PixelDecoder,
    )

    private suspend fun library(of: Map<String, Int>): Analysed {
        val h = PipelineHarness()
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
        h.models.installFake(fakeCatalog().packFor(Component.People))
        h.models.installFake(fakeCatalog().comparerAddOn)
        val centres = of.keys.associateWith { fake.person() }
        var id = 0L
        val who = people.associate { (photo, person) -> photo to fake.face(++id, centres.getValue(person)) }
        val runtime =
            FakeRuntime().apply {
                faceIn = h.faces(decoder, who)
                embeds = { model, _ -> alike.takeIf { model.name == r50.name } }
            }
        h.analysis(runtime, decoder).slice { true }
        h.people.refresh()
        return Analysed(h, Library(h.catalog.db, h.files), runtime, decoder)
    }

    private suspend fun Analysed.compare(faces: Int? = null) {
        val stop = faces?.let { runtime.embedCalls.size + it }
        val analysis = h.analysis(runtime, decoder, mode = PeopleMode.MostAccurate)
        analysis.slice { stop == null || runtime.embedCalls.size < stop }
    }

    @Test
    fun `a library half-way through compare groups with the first comparer only`() =
        runTest {
            val lib = library(mapOf("a" to 4, "b" to 4))

            lib.compare(faces = 4)
            lib.h.people.refresh()

            assertEquals(listOf(4, 4), lib.library.people().map { it.photos })
        }

    @Test
    fun `the switch to a comparer is all or nothing, and comes once compare has nothing left`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            lib.compare(faces = 2)

            assertFalse(lib.h.store.switchComparer(r50.key))
            assertEquals(mbf.key, lib.h.store.activeComparer())

            lib.compare()

            assertEquals(r50.key, lib.h.store.activeComparer())
        }

    @Test
    fun `before any face is found, Most accurate doesn't switch`() =
        runTest {
            val h = PipelineHarness()
            h.indexed("a.jpg", "b.jpg")
            h.models.installFake(fakeCatalog().packFor(Component.People))
            h.models.installFake(fakeCatalog().comparerAddOn)
            val runtime = FakeRuntime().apply { faceIn = { null } }
            h.analysis(runtime, batch = 1, mode = PeopleMode.MostAccurate).slice { runtime.detected < 1 }

            assertFalse(h.store.switchComparer(r50.key))
            assertEquals(mbf.key, h.store.activeComparer())
        }

    @Test
    fun `going back to Standard before the switch drops the second comparer`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            lib.compare(faces = 2)

            lib.h.analysis(lib.runtime, lib.decoder).pending()

            assertEquals(4, lib.h.store.facesLacking(r50.key))
        }

    @Test
    fun `going back to Standard switches at once, drops the second comparer and removes its pack`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            lib.compare()
            val h = lib.h
            // A new photo still to find faces in: going back doesn't wait for it.
            h.source.put("new.jpg", testJpeg("2024:01:01 10:00:00"))
            h.list()
            h.readDetails()
            h.fetchPreviews()
            var mode = PeopleMode.MostAccurate
            val features =
                SmartFeatures(
                    fakeCatalog(),
                    h.models,
                    ModelFetcher(h.models, { Long.MAX_VALUE }, OkHttpClient()),
                    h.store,
                    { true },
                    {},
                    { mode },
                    { mode = it },
                    { true },
                )

            assertEquals(SmartFeatures.ModeChange.Done, features.setMode(PeopleMode.Standard))

            assertEquals(mbf.key, h.store.activeComparer())
            assertEquals(4, h.store.facesLacking(r50.key))
            assertEquals(Models.State.Off, h.models.state(fakeCatalog().comparerAddOn))
        }

    @Test
    fun `going back to Standard ends a compare slice under way and keeps none of its vectors`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            val h = lib.h
            var mode = PeopleMode.MostAccurate
            val features =
                SmartFeatures(
                    fakeCatalog(),
                    h.models,
                    ModelFetcher(h.models, { Long.MAX_VALUE }, OkHttpClient()),
                    h.store,
                    { true },
                    {},
                    { mode },
                    { mode = it },
                    { true },
                )
            val analysis =
                Analysis(
                    h.catalog.db,
                    h.store,
                    fakeCatalog(),
                    h.models,
                    lib.runtime,
                    lib.decoder,
                    h.files,
                    WorkAttempts(h.catalog.db, h.clock),
                    Activity(h.clock),
                    h.clock,
                    { _, _ -> },
                    mode = { mode },
                )
            val first = lib.runtime.embedCalls.size + 1

            val slice =
                analysis.slice {
                    if (lib.runtime.embedCalls.size == first && mode == PeopleMode.MostAccurate) {
                        runBlocking { features.setMode(PeopleMode.Standard) }
                    }
                    true
                }

            assertEquals(Pipeline.Slice.More, slice)
            assertEquals(4, h.store.facesLacking(r50.key))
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

            assertEquals(r50.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a missing photo doesn't hold back the switch`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            // The last photo: the decoder looks up the content key of every photo before it.
            lib.h.source.remove("a3.jpg")
            lib.h.list()

            lib.compare()

            assertEquals(r50.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a photo in a hidden folder doesn't hold back the switch`() =
        runTest {
            val lib = library(mapOf("a" to 4, "trip/a" to 1))
            Scanner(lib.h.catalog.db, lib.h.clock).skipFolder(lib.h.catalog.sourceId, "trip", skipped = true)

            lib.compare()

            assertEquals(r50.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a catalog rebuilt as far as listing doesn't make the switch`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            lib.compare(faces = 2)
            val rebuilt = lib.h.rebuilt()
            rebuilt.list()
            rebuilt.store.mirror()

            rebuilt.analysis(lib.runtime, lib.decoder, mode = PeopleMode.MostAccurate).pending()

            assertEquals(mbf.key, rebuilt.store.activeComparer())
        }

    @Test
    fun `a complete comparer lacking most faces stays active`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            listOf("a1.jpg", "a2.jpg", "a3.jpg").forEach(lib.h.source::remove)
            lib.h.list()
            lib.compare()

            lib.h.store.switchComparer(r50.key, mbf.key)
            lib.h.store.switchComparer(r50.key, mbf.key)

            assertEquals(r50.key, lib.h.store.activeComparer())
        }

    @Test
    fun `a comparer whose file has another hash now keeps its network's profile`() =
        runTest {
            val lib = library(mapOf("a" to 4))
            val hash = "0".repeat(64)
            val rehashed =
                ModelCatalog(
                    fakeCatalog().packs.map { pack ->
                        pack.copy(
                            downloads =
                                pack.downloads.map {
                                    if (it is ModelPack.Download.File &&
                                        it.file == mbf.file
                                    ) {
                                        it.copy(sha256 = hash)
                                    } else {
                                        it
                                    }
                                },
                            models = pack.models.map { if (it == mbf) it.copy(sha256 = hash) else it },
                        )
                    },
                    emptyList(),
                )

            People(lib.h.store, lib.h.catalog.db, lib.h.choices.people, models = rehashed).refresh()

            assertEquals(listOf(4), lib.library.people().map { it.photos })
        }

    @Test
    fun `a named person keeps every confirmed face across both switches`() =
        runTest {
            val lib = library(mapOf("a" to 8))
            val h = lib.h
            val asha =
                assertIs<People.Undoable.Done>(
                    h.people.rename(
                        lib.library
                            .people()
                            .single()
                            .id,
                        DisplayName.parse("Asha"),
                    ),
                ).id

            lib.compare()
            h.people.refresh()
            val accurate =
                lib.library
                    .people()
                    .single { it.id == asha }
                    .photos
            h.store.locked {
                h.store.switchComparer(mbf.key)
                h.store.dropComparer(r50.key)
            }
            h.people.refresh()

            assertEquals(8, accurate)
            assertEquals(
                8,
                lib.library
                    .people()
                    .single { it.id == asha }
                    .photos,
            )
        }
}
