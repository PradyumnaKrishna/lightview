// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import java.io.File

/** Upright, interleaved RGB bytes, row by row from the top left. */
class Pixels(val width: Int, val height: Int, val rgb: ByteArray) {
    init {
        require(width > 0 && height > 0) { "Empty image: ${width}x$height" }
        require(rgb.size == width * height * 3) { "Expected ${width * height * 3} bytes, got ${rgb.size}" }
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

/** Classified once where the runtime is called, so the core never handles a runtime's exceptions. */
sealed interface Inferred<out T> {
    data class Done<T>(val value: T) : Inferred<T>

    sealed interface Failure : Inferred<Nothing> {
        val detail: String
    }

    /** The model can't load or run at all: nothing more is analysed with it until it is downloaded again. */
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
    val pack: ModelPack
}

interface FaceDetector : ModelPort {
    fun detect(image: Pixels): Inferred<List<DetectedFace>>
}

/** Not unit length: the length says how well the model sees the face ([FaceQuality.norm]). */
interface FaceEmbedder : ModelPort {
    fun embed(chips: List<Pixels>): Inferred<List<FloatArray>>
}

interface ImageEncoder : ModelPort {
    fun encode(image: Pixels): Inferred<FloatArray>
}

/** Opens [ModelPort]s from an installed pack's files; a file that won't load gives [Inferred.ModelBroken]. */
interface ModelRuntime {
    /** A component is analysed only when all its roles are here. */
    val roles: Set<Role>

    fun faceDetector(pack: ModelPack, file: File): Inferred<FaceDetector>

    fun faceEmbedder(pack: ModelPack, file: File): Inferred<FaceEmbedder>

    fun imageEncoder(pack: ModelPack, file: File): Inferred<ImageEncoder>
}

fun interface PixelDecoder {
    /** Null when undecodable; never enlarges. */
    fun decode(master: File, longSide: Int): Pixels?
}
