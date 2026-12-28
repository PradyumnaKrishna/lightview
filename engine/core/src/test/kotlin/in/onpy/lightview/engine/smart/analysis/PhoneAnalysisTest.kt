// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.data.db.StorageFull
import `in`.onpy.lightview.engine.data.db.openDerived
import `in`.onpy.lightview.engine.facesOf
import `in`.onpy.lightview.engine.imageVector
import `in`.onpy.lightview.engine.kept.db.Master
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.library.folders.testFolders
import `in`.onpy.lightview.engine.library.scan.PhoneIndex
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.scan.SweepGuard
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakePixelDecoder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.PhoneOriginals
import `in`.onpy.lightview.engine.models.PhoneOriginals.Original
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.smart.photosearch.FirstIndexing
import `in`.onpy.lightview.engine.source.PhoneAccess
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.OwnerReadGate
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneAnalysisTest {
    private val derived = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val h = PipelineHarness(derived = openDerived(derived))
    private val media = FakePhoneMedia()
    private val originals = Files.createTempDirectory("originals").toFile()
    private val phoneId =
        h.catalog.db.transactionWithResult {
            h.catalog.db.librarySourceQueries
                .insert("phone", "", "phone", 1)
            h.catalog.db.librarySourceQueries
                .lastInsertedId()
                .executeAsOne()
        }

    private suspend fun onPhone(bytes: ByteArray): String {
        val id = media.add("DCIM/Camera", "IMG_1.jpg", bytes)
        File(originals, id.toString()).writeBytes(bytes)
        Scanner(h.catalog.db, sweepGuard = SweepGuard.PROBES_ONLY).scan(phoneId, PhoneSource(media))
        MetadataProcessor(h.catalog.db, h.kept, h.catalog.choices(h.user).marks, noZones, keeps = false)
            .process(phoneId, PhoneSource(media), budget = null)
        return h.catalog.db.assetQueries
            .forLocator(phoneId, id.toString())
            .executeAsOne()
            .id
    }

    private fun failedOf(vararg keys: String) =
        h.derived.derivedQueries
            .analysedAmong(keys.toList())
            .executeAsList()
            .filterNot {
                h.derived.derivedQueries
                    .hasDoneAnalysis(it.content_key, it.pass)
                    .executeAsOne()
            }.map { it.content_key }

    private fun contentOf(assetId: String) =
        h.catalog.db.previewQueries
            .contentKeysOf(listOf(assetId))
            .executeAsOne()

    private fun original(phoneId: Long, side: Int): Original =
        FakePixelDecoder().decode(File(originals, phoneId.toString()), side)?.let(Original::Decoded)
            ?: Original.Undecodable

    // Readable as Android's store is: not at all while the app can't see the phone's photos.
    private fun analysis(runtime: ModelRuntime = FakeRuntime(), decode: PhoneOriginals = PhoneOriginals(::original)) =
        h.analysis(
            runtime,
            originals =
                object : PhoneOriginals by decode {
                    override val readable get() = media.access != PhoneAccess.None
                },
        )

    @Test
    fun `a photo on the phone gets faces and an image vector from its original, with no preview kept`() =
        runTest {
            Component.entries.forEach { h.models.installFake(fakePlans().packFor(it)) }
            val key = contentOf(onPhone(testJpeg("2025:07:10 10:00:00")))

            analysis().slice { true }

            assertEquals(1, h.facesOf(key).size)
            assertNotNull(h.imageVector(key))
            assertNull(h.kept.master(key))
        }

    @Test
    fun `a photo both on the phone and in Drive is analysed once`() =
        runTest {
            h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
            h.indexed("a.jpg")
            val phone = onPhone(testJpeg("2025:07:10 10:00:00"))
            val runtime = FakeRuntime()

            analysis(runtime).slice { true }

            assertEquals(h.contentKey("a.jpg"), contentOf(phone))
            assertEquals(1, runtime.encoded)
        }

    // A kept failure the catalog no longer mirrors: a retry interrupted, or a rebuilt catalog.
    @Test
    fun `a photo on the phone whose kept preview failed is read from its original`() =
        runTest {
            Component.entries.forEach { h.models.installFake(fakePlans().packFor(it)) }
            val key = contentOf(onPhone(testJpeg("2025:07:10 10:00:00")))
            h.kept.putMaster(Master(key, 1, null, null, null, 0, 0, failure = "undecodable", decoder_version = 1))

            analysis().slice { true }

            assertEquals(1, h.facesOf(key).size)
        }

    @Test
    fun `with no photo access phone photos aren't tried, Drive's are`() =
        runTest {
            h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
            h.indexed("a.jpg")
            onPhone(testJpeg("2025:07:10 10:00:00"))
            onPhone(testJpeg("2025:07:11 10:00:00"))
            media.access = PhoneAccess.None
            var asked = 0
            val runtime = FakeRuntime()
            val analysis = analysis(runtime) { _, _ -> Original.Undecodable.also { asked++ } }

            analysis.slice { true }

            assertEquals(1, runtime.encoded)
            assertEquals(0, asked)
            assertNull(analysis.later())
        }

    @Test
    fun `a phone photo Android can't read now is tried again once access is back`() =
        runTest {
            h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
            val key = contentOf(onPhone(testJpeg("2025:07:10 10:00:00")))
            val index =
                PhoneIndex(
                    h.catalog.db,
                    testFolders(h.catalog.db, h.catalog.choices(h.user).folders, phone = media).sources,
                    MetadataProcessor(h.catalog.db, h.kept, h.catalog.choices(h.user).marks, noZones, keeps = false),
                    h.clock,
                    Activity(h.clock),
                    OwnerReadGate(),
                    object : PhoneIndex.Effects {
                        override fun changed(firstRead: Boolean) = Unit

                        override fun storageFull(cause: StorageFull) = Unit
                    },
                )
            media.picked = emptySet()
            index.update()
            var readable = false
            val runtime = FakeRuntime()
            val analysis = analysis(runtime) { id, side -> if (readable) original(id, side) else Original.Unavailable }

            analysis.slice { true }
            assertEquals(
                emptyList(),
                h.derived.derivedQueries
                    .analysedAmong(listOf(key))
                    .executeAsList(),
            )

            media.picked = null
            readable = true
            index.update()
            analysis.slice { true }

            assertEquals(1, runtime.encoded)
        }

    @Test
    fun `Photo search's first indexing ends without the photos Android won't give`() =
        runTest {
            h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
            h.indexed("a.jpg")
            onPhone(testJpeg("2025:07:11 10:00:00"))
            val analysis = analysis { _, _ -> Original.Unavailable }
            val indexing = FirstIndexing(h.store.images, analysis.counts) { 0 }
            assertFalse(indexing.over())

            analysis.slice { true }

            assertTrue(indexing.over())
        }

    @Test
    fun `Photo search's first indexing ends without the phone's photos while the app can't see them`() =
        runTest {
            h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
            h.indexed("a.jpg")
            onPhone(testJpeg("2025:07:11 10:00:00"))
            media.access = PhoneAccess.None
            val analysis = analysis()

            analysis.slice { true }

            assertTrue(FirstIndexing(h.store.images, analysis.counts) { 0 }.over())
        }

    @Test
    fun `a phone photo Android can't decode is recorded failed`() =
        runTest {
            h.models.installFake(fakePlans().packFor(Component.PhotoSearch))
            val key = contentOf(onPhone(testJpeg("2025:07:10 10:00:00")))

            analysis { _, _ -> Original.Undecodable }.slice { true }

            assertEquals(listOf(key), failedOf(key))
        }
}
