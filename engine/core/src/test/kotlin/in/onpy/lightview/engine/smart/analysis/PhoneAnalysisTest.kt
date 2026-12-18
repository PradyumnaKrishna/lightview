// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.imageVector
import `in`.onpy.lightview.engine.library.details.MetadataProcessor
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.library.scan.SweepGuard
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.FakePixelDecoder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.fakeCatalog
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.source.FakePhoneMedia
import `in`.onpy.lightview.engine.source.PhoneSource
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PhoneAnalysisTest {
    private val h = PipelineHarness()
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

    private fun contentOf(assetId: String) =
        h.catalog.db.previewQueries
            .contentKeysOf(listOf(assetId))
            .executeAsOne()

    private fun analysis(runtime: ModelRuntime = FakeRuntime()) =
        h.analysis(runtime, originals = {
            phoneId,
            side,
            ->
            FakePixelDecoder().decode(File(originals, phoneId.toString()), side)
        })

    @Test
    fun `a photo on the phone gets faces and an image vector from its original, with no preview kept`() =
        runTest {
            Component.entries.forEach { h.models.installFake(fakeCatalog().packFor(it)) }
            val key = contentOf(onPhone(testJpeg("2025:07:10 10:00:00")))

            analysis().slice { true }

            assertEquals(1, h.store.faces(key).size)
            assertNotNull(h.imageVector(key))
            assertNull(h.kept.master(key))
        }

    @Test
    fun `a photo both on the phone and in Drive is analysed once`() =
        runTest {
            h.models.installFake(fakeCatalog().packFor(Component.PhotoSearch))
            h.indexed("a.jpg")
            val phone = onPhone(testJpeg("2025:07:10 10:00:00"))
            val runtime = FakeRuntime()

            analysis(runtime).slice { true }

            assertEquals(h.contentKey("a.jpg"), contentOf(phone))
            assertEquals(1, runtime.encoded)
        }
}
