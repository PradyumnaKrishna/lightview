// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.data.identity.FaceBox
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.models.mbfProfile
import `in`.onpy.lightview.engine.smart.analysis.FaceQuality
import `in`.onpy.lightview.engine.smart.analysis.FakeFaces
import kotlin.test.Test
import kotlin.test.assertEquals

class CoversTest {
    private val fake = FakeFaces()

    private fun face(id: Long, shot: FloatArray, quality: FaceQuality, taken: Long, spread: Float = 0f): People.Face {
        fake.face(id, shot, spread)
        val key = FaceKey(Fingerprint(id.toString(16).padStart(64, '0')), FaceBox(200, 200, 400, 460))
        return People.Face(id, key, "c$id", quality, mbfProfile, taken)
    }

    @Test
    fun `a burst shows one frame on the first page, its others after the blurred face`() {
        val day = 86_400_000L
        val burst = fake.person()
        // A second apart and about 0.99 alike, sharpest first.
        val frames =
            listOf(100f, 90f, 80f).mapIndexed { i, sharp ->
                face(1L + i, burst, FakeFaces.GOOD.copy(sharpness = sharp), day + 1_000L * i, spread = 0.03f)
            }
        val clear = (4L..5L).map { face(it, fake.person(), FakeFaces.GOOD, taken = it * 10 * day) }
        val blurred = face(6, fake.person(), FakeFaces.GOOD.copy(sharpness = 12f), taken = 60 * day)

        val order = coverOrder(listOf(blurred) + frames.reversed() + clear, fake.vectors())

        assertEquals(clear + frames[0] + blurred + frames.drop(1), order)
    }
}
