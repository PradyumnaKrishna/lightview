// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import kotlin.test.Test
import kotlin.test.assertContentEquals

private const val SIDE = 16
private const val PLANE_SIDE = 20

class PixelsTest {
    // Each channel takes all 256 values once, each a different function of position, so a channel swap shows.
    private val image =
        Pixels(
            SIDE,
            SIDE,
            ByteArray(SIDE * SIDE * 3) {
                val at = it / 3
                val x = at % SIDE
                val y = at / SIDE
                when (it % 3) {
                    0 -> y * SIDE + x
                    1 -> x * SIDE + y
                    else -> 255 - (y * SIDE + x)
                }.toByte()
            },
        )

    private fun contract(mean: Float, std: Float) =
        ModelPack.Contract.Image("in", PLANE_SIDE, PLANE_SIDE, mean, std, emptyList(), 0)

    // The per-pixel expression each runtime used, compared bit for bit.
    private fun expected(mean: Float, std: Float): FloatArray {
        val plane = PLANE_SIDE * PLANE_SIDE
        return FloatArray(3 * plane) { i ->
            val c = i / plane
            val x = i % plane % PLANE_SIDE
            val y = i % plane / PLANE_SIDE
            val v = if (x < SIDE && y < SIDE) image.rgb[(y * SIDE + x) * 3 + c].toInt() and 0xFF else 0
            (v - mean) / std
        }
    }

    @Test
    fun `an image packs channels first at the top left, black around it, normalised as each runtime did`() {
        for ((mean, std) in listOf(127.5f to 128f, 127.5f to 127.5f)) {
            val out = FloatArray(3 * PLANE_SIDE * PLANE_SIDE)
            image.planes(contract(mean, std), out)

            assertContentEquals(expected(mean, std), out)
        }
    }

    @Test
    fun `packing from an offset leaves the rest of the array alone`() {
        val planes = 3 * PLANE_SIDE * PLANE_SIDE
        val out = FloatArray(3 * planes) { Float.NaN }
        image.planes(contract(127.5f, 127.5f), out, at = planes)

        val untouched = FloatArray(planes) { Float.NaN }
        assertContentEquals(untouched + expected(127.5f, 127.5f) + untouched, out)
    }

    @Test
    fun `packs channels last and uses the contract's pad value`() {
        val contract =
            ModelPack.Contract.Image(
                "in",
                PLANE_SIDE,
                PLANE_SIDE,
                mean = 0f,
                std = 255f,
                outputs = emptyList(),
                dimension = 0,
                layout = ModelPack.Contract.Layout.Nhwc,
                pad = 114,
            )
        val out = FloatArray(3 * PLANE_SIDE * PLANE_SIDE)
        image.planes(contract, out)

        val expected =
            FloatArray(3 * PLANE_SIDE * PLANE_SIDE) { i ->
                val pixel = i / 3
                val c = i % 3
                val x = pixel % PLANE_SIDE
                val y = pixel / PLANE_SIDE
                val v = if (x < SIDE && y < SIDE) image.rgb[(y * SIDE + x) * 3 + c].toInt() and 0xFF else 114
                v / 255f
            }
        assertContentEquals(expected, out)
    }
}
