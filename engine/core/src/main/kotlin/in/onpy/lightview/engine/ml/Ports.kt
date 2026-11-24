// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import java.io.File

/**
 * A decoded image as the models see it: [width] × [height] pixels, upright (the file's
 * orientation already applied), as interleaved RGB bytes, row by row from the top left.
 * Decoding is the platform's job; the core only ever sees these.
 */
class Pixels(val width: Int, val height: Int, val rgb: ByteArray) {
    init {
        require(width > 0 && height > 0) { "Empty image: ${width}x$height" }
        require(rgb.size == width * height * 3) { "Expected ${width * height * 3} bytes, got ${rgb.size}" }
    }
}

/**
 * A face a [FaceDetector] found, in the detector's input image's coordinates as fractions
 * of its width and height (0–1): its box, its five keypoints (left eye, right eye, nose,
 * left and right mouth corners, as the person faces the camera) and the detector's score.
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
 * What one inference gave: the [Done] value, or why there is none. Classified once, where
 * the runtime is called, so the core never handles a runtime's exceptions.
 */
sealed interface Inferred<out T> {
    data class Done<T>(val value: T) : Inferred<T>

    /**
     * The model can't run at all (its file failed to load, or the runtime refused it): the
     * component is broken until downloaded again, and nothing more is analysed with it.
     */
    data class ModelBroken(val detail: String) : Inferred<Nothing>

    /** The model ran but refused this one input: that photo is recorded as failed for this derivation. */
    data class InputRejected(val detail: String) : Inferred<Nothing>
}

/**
 * The places inference happens (the text encoder joins them with free-text search). Each
 * port is opened from an installed [ModelPack] by
 * the platform (ONNX Runtime in `engine/ml`), holds its session until [close], and is used
 * from one thread at a time. Tests use the fakes.
 */
interface ModelPort : AutoCloseable {
    /** The pack whose files this port runs. */
    val pack: ModelPack
}

/** Finds faces in an upright photo. */
interface FaceDetector : ModelPort {
    fun detect(image: Pixels): Inferred<List<DetectedFace>>
}

/**
 * Turns face chips (aligned to ArcFace's template by [Align]; the pack's input size, square)
 * into one vector each, in order, as the model gives them: not made unit length, since the
 * length says how well the model sees the face ([FaceQuality.norm]).
 */
interface FaceEmbedder : ModelPort {
    fun embed(chips: List<Pixels>): Inferred<List<FloatArray>>
}

/** Turns a photo into one vector; the text half that searches them comes with free-text search. */
interface ImageEncoder : ModelPort {
    fun encode(image: Pixels): Inferred<FloatArray>
}

/**
 * Opens [ModelPort]s from an installed pack's files: the platform's inference runtime
 * (ONNX Runtime in `engine/ml`). A file that won't load gives [Inferred.ModelBroken].
 */
interface ModelRuntime {
    /** A component is analysed only when all its roles are here. */
    val roles: Set<Role>

    fun faceDetector(pack: ModelPack, file: File): Inferred<FaceDetector>

    fun faceEmbedder(pack: ModelPack, file: File): Inferred<FaceEmbedder>

    fun imageEncoder(pack: ModelPack, file: File): Inferred<ImageEncoder>
}

/** Decodes a kept master for analysis: the platform's image decoder. */
fun interface PixelDecoder {
    /**
     * [master] (a kept preview, already upright) scaled so its longer side is at most
     * [longSide], never enlarged; null when it can't be decoded.
     */
    fun decode(master: File, longSide: Int): Pixels?
}
