// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import kotlin.math.abs

/**
 * How well a face can be told apart from others, from what analysis saw:
 * - [size]: the longer side of its box, in pixels of the master it was cut from;
 * - [score]: the detector's;
 * - [sharpness]: variance of the Laplacian over its grey chip, leaving out the side it is
 *   turned away from (background there says nothing about the face);
 * - [yaw]: how far it is turned aside, signed, 0 facing the camera and about ±1 in profile;
 * - [pitch]: how far it looks up or down, 0 as ArcFace's template;
 * - [norm]: the matcher's vector length before it is made unit length, low for faces the
 *   model sees poorly (ArcFace-trained models learn this; a floor, not a ranking).
 *
 * Kept with each face, so [tier]'s bars can change without analysing again.
 */
data class FaceQuality(
    val size: Int,
    val score: Float,
    val sharpness: Float,
    val yaw: Float,
    val pitch: Float,
    val norm: Float,
) {
    enum class Tier {
        Good,

        Fair,

        Poor,
    }

    /** The face's [Tier] under [bars]. */
    fun tier(bars: Bars = Bars.DEFAULT): Tier =
        when {
            size < bars.poor.size || score < bars.poor.score || sharpness < bars.poor.sharpness ||
                abs(yaw) > bars.poor.yaw || abs(pitch) > bars.poor.pitch || norm < bars.poor.norm -> Tier.Poor

            size < bars.good.size || score < bars.good.score || sharpness < bars.good.sharpness ||
                abs(yaw) > bars.good.yaw || abs(pitch) > bars.good.pitch || norm < bars.good.norm -> Tier.Fair

            else -> Tier.Good
        }

    data class Bar(
        val size: Int,
        val score: Float,
        val sharpness: Float,
        val yaw: Float,
        val pitch: Float,
        val norm: Float,
    )

    /** The bar a face must meet to be [Tier.Good], and the one under which it is [Tier.Poor]. */
    data class Bars(val good: Bar, val poor: Bar) {
        companion object {
            /**
             * Measured on public faces with SCRFD and MobileFaceNet, portraits and made-up group
             * photos; measured again when a model changes. Good is
             * where faces are told apart 95% of the time, Poor under 60%; a yaw of 1 keeps profiles Fair.
             */
            val DEFAULT =
                Bars(
                    good = Bar(size = 40, score = 0.75f, sharpness = 40f, yaw = 0.5f, pitch = 0.3f, norm = 22f),
                    poor = Bar(size = 24, score = 0.6f, sharpness = 10f, yaw = 1f, pitch = 0.45f, norm = 18f),
                )
        }
    }

    companion object {
        /** How far the nose may sit from the eyes' midline, over half the eyes' distance, and still face the camera. */
        private const val FRONTAL = 0.4f

        /**
         * The quality of a face whose five [points] (in pixels of the master its chip came from)
         * the detector scored [score], with its box's longer side [size], its aligned [chip]
         * (fitted to [template]) and the matcher's [norm].
         */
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
