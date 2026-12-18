// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.Detection
import `in`.onpy.lightview.engine.models.FaceEmbedder
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.Inferred
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.Role
import `in`.onpy.lightview.engine.models.fakeFace
import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import java.io.File
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PassRunnerTest {
    @Test
    fun `a photo with many faces is embedded in small batches and keeps every vector in order`() {
        val pack = ModelCatalog.RELEASE.packFor(Component.People)
        val finder = pack.model(Role.FaceDetector)
        val comparer = pack.model(Role.FaceEmbedder)
        val pass = Pass.Find(PassId.Faces, 10, 1, finder, comparer, Select.Every)
        val faces =
            (0 until 40).map {
                fakeFace(
                    it % 8 * 0.12f,
                    it / 8 * 0.18f,
                    it % 8 * 0.12f + 0.1f,
                    it / 8 * 0.18f + 0.15f,
                )
            }
        val runtime = FakeRuntime().apply { sees = { _, _ -> Detection(faces, 0.9f) } }
        val photo = Pixels(200, 200, ByteArray(200 * 200 * 3) { (it * 7 + it / 600).toByte() })

        val result =
            PassPorts(runtime, mapOf(finder to File("f"), comparer to File("c")), Towers()).use {
                PassRunner.run(pass, it, photo, PassReport(pass, reused = false))
            }

        val kept = assertIs<DerivedStore.Result.Faces>(assertIs<PassResult.Kept>(result).result)
        assertEquals(40, kept.faces.size)
        assertTrue(runtime.embedCalls.all { it.size <= 16 })
        val embedder = runtime.faceEmbedder(comparer, File("c")).let { assertIs<Inferred.Done<FaceEmbedder>>(it).value }
        runtime.embedCalls.flatten().zip(kept.faces).forEach { (chip, face) ->
            val raw = assertIs<Inferred.Done<List<FloatArray>>>(embedder.embed(listOf(chip))).value.single()
            val norm = sqrt(raw.fold(0.0) { s, x -> s + x * x }).toFloat()
            assertContentEquals(FloatArray(raw.size) { raw[it] / norm }, face.vector)
        }
    }
}
