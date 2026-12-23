// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.DetectedFace
import `in`.onpy.lightview.engine.models.Pixels
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Kept with each face, so [tier]'s bars can change without analysing again, except to a lower Poor bar: a
 * poor face is stored with no vector. [size] is in pixels of the master; [yaw] runs from 0 facing the camera to about ±1 in profile; [norm] (the comparer's vector
 * length, low for faces it sees poorly) is null until the comparer embeds the face.
 */
data class FaceQuality(
    val size: Int,
    val score: Float,
    val sharpness: Float,
    val yaw: Float,
    val pitch: Float,
    val norm: Float?,
) {
    enum class Tier {
        Good,

        Fair,

        Poor,
    }

    fun tier(profile: FaceProfile): Tier {
        val bars = profile.bars
        return when {
            size < bars.poor.size || score < bars.poor.score || sharpness < bars.poor.sharpness ||
                abs(yaw) > bars.poor.yaw || abs(pitch) > bars.poor.pitch || below(bars.poor.norm) -> Tier.Poor

            size < bars.good.size || score < bars.good.score || sharpness < bars.good.sharpness ||
                abs(yaw) > bars.good.yaw || abs(pitch) > bars.good.pitch || below(bars.good.norm) -> Tier.Fair

            else -> Tier.Good
        }
    }

    private fun below(bar: Float) = norm != null && norm < bar

    /**
     * A weighted geometric mean of ramped signals, so one poor signal pulls a face well down without
     * having the last word; the norm weighs most.
     */
    fun cover(profile: FaceProfile): Double {
        val norm = profile.coverNorm.let { ramp(norm ?: it.start, it.start, it.endInclusive) }
        val sharp = ramp(ln(maxOf(sharpness, 1f)), ln(15f), ln(120f))
        val size =
            ramp(
                ln(maxOf(size, 1).toFloat()),
                ln(
                    profile.bars.good.size
                        .toFloat(),
                ),
                ln(160f),
            )
        val frontal = (1 - 0.9 * ramp(abs(yaw), 0.25f, 0.9f) - 0.5 * ramp(abs(pitch), 0.2f, 0.45f)).coerceIn(0.0, 1.0)
        val detector = ramp(score, 0.6f, 0.85f)
        return exp(
            0.40 * ln(norm + E) + 0.25 * ln(sharp + E) + 0.15 * ln(size + E) + 0.15 * ln(frontal + E) +
                0.05 * ln(detector + E),
        )
    }

    private fun ramp(x: Float, from: Float, to: Float): Double =
        ((x - from) / (to - from)).toDouble().coerceIn(0.0, 1.0)

    data class Bar(
        val size: Int,
        val score: Float,
        val sharpness: Float,
        val yaw: Float,
        val pitch: Float,
        val norm: Float,
    )

    data class Bars(val good: Bar, val poor: Bar)

    companion object {
        /** How far the nose may sit from the eyes' midline, over half the eyes' distance, and still face the camera. */
        private const val FRONTAL = 0.4f

        /** Keeps a signal at 0 from zeroing [cover]'s product, so the others still order such faces. */
        private const val E = 1e-3

        fun of(
            points: List<DetectedFace.Point>,
            template: List<DetectedFace.Point>,
            size: Int,
            score: Float,
            chip: Pixels,
            norm: Float,
        ): FaceQuality {
            // Pose is read in the chip's frame, where roll and scale are gone.
            val m = Align.similarity(points, template)
            val p =
                points.map {
                    DetectedFace.Point(
                        m[0] * it.x + m[1] * it.y + m[2],
                        m[3] * it.x + m[4] * it.y + m[5],
                    )
                }
            val yaw = yaw(p)
            return FaceQuality(size, score, sharpness(chip, yaw), yaw, pitch(p, template), norm)
        }

        /** Positive when the nose is to the right as seen. */
        fun yaw(points: List<DetectedFace.Point>): Float {
            val (le, re, nose) = points
            val half = abs(re.x - le.x) / 2
            if (half <= 0f) return 1f
            return ((nose.x - (le.x + re.x) / 2) / half).coerceIn(-1f, 1f)
        }

        /** 0 as the template, positive looking down. */
        fun pitch(points: List<DetectedFace.Point>, template: List<DetectedFace.Point>): Float {
            fun at(p: List<DetectedFace.Point>): Float {
                val eyes = (p[0].y + p[1].y) / 2
                val mouth = (p[3].y + p[4].y) / 2
                return if (mouth - eyes <= 0f) 1f else (p[2].y - eyes) / (mouth - eyes)
            }
            return at(points) - at(template)
        }

        /**
         * Leaves out where a turned face shows background: a quarter of the columns each side when
         * frontal, else the half it is turned towards.
         */
        fun sharpness(chip: Pixels, yaw: Float): Float {
            val w = chip.width
            val h = chip.height
            val (from, to) =
                when {
                    yaw > FRONTAL -> 0 to w / 2
                    yaw < -FRONTAL -> w / 2 to w
                    else -> w / 4 to w - w / 4
                }
            if (to - from < 3 || h < 3) return 0f

            fun grey(x: Int, y: Int): Float {
                val i = (y * w + x) * 3
                return 0.299f * (chip.rgb[i].toInt() and 0xFF) + 0.587f * (chip.rgb[i + 1].toInt() and 0xFF) +
                    0.114f * (chip.rgb[i + 2].toInt() and 0xFF)
            }
            var sum = 0.0
            var squares = 0.0
            var n = 0
            for (y in 1 until h - 1) {
                for (x in from + 1 until to - 1) {
                    val l =
                        (
                            grey(
                                x - 1,
                                y,
                            ) + grey(x + 1, y) + grey(x, y - 1) + grey(x, y + 1) - 4 * grey(x, y)
                        ).toDouble()
                    sum += l
                    squares += l * l
                    n++
                }
            }
            val mean = sum / n
            return (squares / n - mean * mean).toFloat()
        }
    }
}
