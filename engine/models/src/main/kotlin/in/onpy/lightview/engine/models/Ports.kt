// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Upright, interleaved RGB bytes, row by row from the top left. */
class Pixels(val width: Int, val height: Int, val rgb: ByteArray) {
    init {
        require(width > 0 && height > 0) { "Empty image: ${width}x$height" }
        require(rgb.size == width * height * 3) { "Expected ${width * height * 3} bytes, got ${rgb.size}" }
    }

    /** Area-weighted averaging, so every platform gets the same detector input. Never enlarges. */
    fun scaledTo(longSide: Int): Pixels {
        require(longSide > 0) { "Long side must be positive" }
        val long = max(width, height)
        if (long <= longSide) return this
        val w = max(1, (width * longSide.toDouble() / long).roundToInt())
        val h = max(1, (height * longSide.toDouble() / long).roundToInt())
        val cols = Spans(width, w)
        val rows = Spans(height, h)
        val across = DoubleArray(w * 3)
        val acc = DoubleArray(w * 3)
        val out = ByteArray(w * h * 3)
        for (y in 0 until h) {
            acc.fill(0.0)
            for (k in rows.offset[y] until rows.offset[y + 1]) {
                val rowAt = (rows.first[y] + k - rows.offset[y]) * width
                for (x in 0 until w) {
                    var r = 0.0
                    var g = 0.0
                    var b = 0.0
                    val from = cols.offset[x]
                    for (j in from until cols.offset[x + 1]) {
                        val at = (rowAt + cols.first[x] + j - from) * 3
                        val share = cols.share[j]
                        r += share * (rgb[at].toInt() and 0xFF)
                        g += share * (rgb[at + 1].toInt() and 0xFF)
                        b += share * (rgb[at + 2].toInt() and 0xFF)
                    }
                    across[x * 3] = r
                    across[x * 3 + 1] = g
                    across[x * 3 + 2] = b
                }
                val weight = rows.share[k]
                for (i in acc.indices) acc[i] += weight * across[i]
            }
            for (i in acc.indices) out[y * w * 3 + i] = (acc[i] + 0.5).toInt().coerceIn(0, 255).toByte()
        }
        return Pixels(w, h, out)
    }

    /**
     * Plain bilinear from pixel centres, as OpenCV's `INTER_LINEAR`, without keeping the aspect ratio:
     * how Photo search's encoder quality was measured.
     */
    fun stretchedTo(w: Int, h: Int): Pixels {
        require(w > 0 && h > 0) { "Empty size: ${w}x$h" }
        val xs = Taps(width, w)
        val ys = Taps(height, h)
        val out = ByteArray(w * h * 3)
        for (y in 0 until h) {
            val top = ys.low[y] * width
            val bottom = ys.high[y] * width
            val fy = ys.weight[y]
            for (x in 0 until w) {
                val fx = xs.weight[x]
                val tl = (top + xs.low[x]) * 3
                val tr = (top + xs.high[x]) * 3
                val bl = (bottom + xs.low[x]) * 3
                val br = (bottom + xs.high[x]) * 3
                for (c in 0 until 3) {
                    val upper = value(tl + c) * (1 - fx) + value(tr + c) * fx
                    val lower = value(bl + c) * (1 - fx) + value(br + c) * fx
                    out[(y * w + x) * 3 + c] = (upper * (1 - fy) + lower * fy + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return Pixels(w, h, out)
    }

    /**
     * As [contract] takes it: in [ModelPack.Contract.Layout] order, each value (v − mean) / std,
     * into [out] from [at]; the rest of the contract's width × height is filled with [contract.pad], normalised.
     */
    fun planes(contract: ModelPack.Contract.Image, out: FloatArray, at: Int = 0) {
        require(width <= contract.width && height <= contract.height) { "Larger than the contract: ${width}x$height" }
        val plane = contract.width * contract.height
        val normalised =
            Array(3) { c ->
                val mean = contract.meanOf(c)
                val std = contract.stdOf(c)
                FloatArray(256) { (it - mean) / std }
            }
        when (contract.layout) {
            ModelPack.Contract.Layout.Nchw -> {
                for (c in 0 until 3) out.fill(normalised[c][contract.pad], at + c * plane, at + (c + 1) * plane)
                for (y in 0 until height) {
                    for (x in 0 until width) {
                        val from = (y * width + x) * 3
                        val to = at + y * contract.width + x
                        for (c in 0 until 3) out[c * plane + to] = normalised[c][rgb[from + c].toInt() and 0xFF]
                    }
                }
            }

            ModelPack.Contract.Layout.Nhwc -> {
                for (pixel in 0 until plane) {
                    val to = at + pixel * 3
                    for (c in 0 until 3) out[to + c] = normalised[c][contract.pad]
                }
                for (y in 0 until height) {
                    val rowFrom = y * width * 3
                    val rowTo = at + y * contract.width * 3
                    for (x in 0 until width) {
                        for (c in 0 until 3) {
                            out[rowTo + x * 3 + c] = normalised[c][rgb[rowFrom + x * 3 + c].toInt() and 0xFF]
                        }
                    }
                }
            }
        }
    }

    private fun value(at: Int) = (rgb[at].toInt() and 0xFF).toFloat()

    /** The two source indices either side of each of [to] destination centres, and the far one's weight. */
    private class Taps(from: Int, to: Int) {
        val low = IntArray(to)
        val high = IntArray(to)
        val weight = FloatArray(to)

        init {
            val scale = from.toDouble() / to
            for (d in 0 until to) {
                val at = ((d + 0.5) * scale - 0.5).coerceIn(0.0, from - 1.0)
                low[d] = at.toInt()
                high[d] = minOf(low[d] + 1, from - 1)
                weight[d] = (at - low[d]).toFloat()
            }
        }
    }

    /**
     * The source indices under each of [to] destinations along an axis of [from] pixels: destination
     * `d` covers `first[d]` onward, one index for each entry of `share` from `offset[d]` to
     * `offset[d + 1]`, the entry being that index's share of `d` (summing to 1).
     */
    private class Spans(from: Int, to: Int) {
        val first = IntArray(to)
        val offset = IntArray(to + 1)
        val share = DoubleArray(from + to)

        init {
            var n = 0
            for (at in 0 until to) {
                val start = at.toDouble() * from / to
                val end = (at + 1).toDouble() * from / to
                first[at] = start.toInt()
                offset[at] = n
                for (i in start.toInt() until minOf(ceil(end).toInt(), from)) {
                    share[n++] = (minOf(i + 1.0, end) - maxOf(i.toDouble(), start)) / (end - start)
                }
            }
            offset[to] = n
        }
    }
}

/**
 * Fractions (0–1) of the input image; keypoints are left eye, right eye, nose, left and right mouth
 * corners, as the person faces the camera.
 */
data class DetectedFace(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val keypoints: List<Point>,
    val score: Float,
) {
    init {
        require(keypoints.size == KEYPOINTS) { "A face has $KEYPOINTS keypoints, got ${keypoints.size}" }
    }

    data class Point(val x: Float, val y: Float)

    companion object {
        const val KEYPOINTS = 5
    }
}

/**
 * [best] is the highest raw score of any anchor, under the floor included: how close a photo without
 * faces came to having one.
 */
data class Detection(val faces: List<DetectedFace>, val best: Float)

/** Classified once where the runtime is called, so the core never handles a runtime's exceptions. */
sealed interface Inferred<out T> {
    data class Done<T>(val value: T) : Inferred<T>

    sealed interface Failure : Inferred<Nothing> {
        val detail: String
    }

    /** Its pass is held back for the rest of the process. */
    data class ModelBroken(override val detail: String) : Failure

    /** That photo is recorded as failed for this derivation. */
    data class InputRejected(override val detail: String) : Failure
}

inline fun <T> Inferred<T>.orElse(failed: (Inferred.Failure) -> T): T =
    when (this) {
        is Inferred.Done -> value
        is Inferred.Failure -> failed(this)
    }

inline fun <T, R> Inferred<T>.map(transform: (T) -> R): Inferred<R> =
    when (this) {
        is Inferred.Done -> Inferred.Done(transform(value))
        is Inferred.Failure -> this
    }

/** Used from one thread at a time. */
interface ModelPort : AutoCloseable {
    val model: Model
}

interface FaceDetector : ModelPort {
    fun detect(image: Pixels): Inferred<Detection>
}

/** Not unit length: the length says how well the model sees the face (FaceQuality.norm). */
interface FaceEmbedder : ModelPort {
    fun embed(chips: List<Pixels>): Inferred<List<FloatArray>>
}

/** The vector as the model gives it; the caller scales it to unit length. */
interface ImageEncoder : ModelPort {
    fun encode(image: Pixels): Inferred<FloatArray>
}

/** Takes exactly the contract's number of token IDs; the vector is not unit length. */
interface TextEncoder : ModelPort {
    fun encode(ids: IntArray): Inferred<FloatArray>
}

/** Whether a model opens on its [Model.accelerator]. */
interface Acceleration {
    /** Asked once as [model] opens. */
    fun accelerates(model: Model): Boolean

    /** The accelerated session failed: [model] runs without it for the rest of the session, or for good. */
    fun refused(model: Model, why: String)

    /** Wraps each call into an accelerator's native code, so a crash inside it is told from one elsewhere. */
    fun <T> inAccelerator(model: Model, call: () -> T): T = call()

    fun closed(model: Model)
}

/**
 * Every model session's threads, never spinning, whether the app is open or not, so analysis keeps one
 * gentle pace and no session reopens as the app comes and goes. Two fit the smallest background cpuset
 * and leave most of an eight-core phone to the UI; with spinning off, an idle pool costs nothing.
 */
const val SESSION_THREADS = 2

/** Opens the phone's model runtimes, with the acceleration the engine decided on. */
fun interface ModelRuntimes {
    fun open(acceleration: Acceleration): ModelRuntime
}

interface ModelRuntime {
    /** A component is analysed only when all its roles are here. */
    val roles: Set<Role>

    /** Whether this runtime can run [role] from [file], by its format and role. */
    fun supports(role: Role, file: File): Boolean = role in roles

    fun faceDetector(model: Model, file: File): Inferred<FaceDetector>

    fun faceEmbedder(model: Model, file: File): Inferred<FaceEmbedder>

    fun imageEncoder(model: Model, file: File): Inferred<ImageEncoder>

    fun textEncoder(model: Model, file: File): Inferred<TextEncoder>

    /** Each model runs on the first runtime that [supports] its role and format. */
    operator fun plus(other: ModelRuntime): ModelRuntime {
        val first = this
        return object : ModelRuntime {
            override val roles = first.roles + other.roles

            override fun supports(role: Role, file: File): Boolean =
                first.supports(role, file) || other.supports(role, file)

            private fun of(role: Role, file: File): ModelRuntime = if (first.supports(role, file)) first else other

            override fun faceDetector(model: Model, file: File) = of(Role.FaceDetector, file).faceDetector(model, file)

            override fun faceEmbedder(model: Model, file: File) = of(Role.FaceEmbedder, file).faceEmbedder(model, file)

            override fun imageEncoder(model: Model, file: File) = of(Role.ImageEncoder, file).imageEncoder(model, file)

            override fun textEncoder(model: Model, file: File) = of(Role.TextEncoder, file).textEncoder(model, file)
        }
    }
}

/**
 * The phone's own files, read where they are when no preview is kept: a photo upright, its own orientation
 * applied, a video as a frame Android gives, both subsampled as [PixelDecoder.decode].
 */
fun interface PhoneOriginals {
    fun decode(phoneId: Long, longSide: Int): Original

    /** False while the app can't see the phone's photos: none would be given, so none is asked for. */
    val readable: Boolean get() = true

    sealed interface Original {
        class Decoded(val pixels: Pixels) : Original

        /** Android read the file and couldn't decode it: the same next time. */
        data object Undecodable : Original

        /** Not readable now: access withdrawn or narrowed, or the store no longer has it. */
        data object Unavailable : Original
    }

    companion object {
        val NONE = PhoneOriginals { _, _ -> Original.Undecodable }
    }
}

fun interface PixelDecoder {
    /**
     * Subsampled by the largest power of two that keeps the long side at least [longSide], and no
     * further: callers scale it themselves, the same on every platform. Null when undecodable.
     */
    fun decode(master: File, longSide: Int): Pixels?
}
