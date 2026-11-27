// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What one pass on one photo gave. */
internal sealed interface PassResult {
    /** Something to keep. */
    data class Kept(val result: DerivedStore.Result) : PassResult

    data class PhotoFailed(val detail: String) : PassResult

    data class Unloadable(val model: Model, val detail: String) : PassResult
}

/**
 * The ports a pass runs on, opened from [runtime] by model the first time each is asked for and
 * kept until [close]. Used from one thread at a time.
 *
 * @param files the installed file of each model the pass uses.
 */
internal class PassPorts(private val runtime: ModelRuntime, private val files: Map<Model, File>) : AutoCloseable {
    private val opened = mutableMapOf<Model, Inferred<ModelPort>>()
    private val openNanos = mutableMapOf<Model, Long>()

    /** Memory the sessions of [pass]'s models not open yet will need. */
    fun unopenedBytes(pass: Pass): Long = pass.models.filter { it !in opened }.sumOf { it.sessionBytes }

    /** How long each model's session took to open, in ms by model name. */
    val openMillis: Map<String, Long> get() = openNanos.entries.associate { it.key.name to it.value / 1_000_000 }

    fun detector(model: Model) = open(model) { runtime.faceDetector(model, files.getValue(model)) }

    fun embedder(model: Model) = open(model) { runtime.faceEmbedder(model, files.getValue(model)) }

    fun encoder(model: Model) = open(model) { runtime.imageEncoder(model, files.getValue(model)) }

    @Suppress("UNCHECKED_CAST")
    private fun <P : ModelPort> open(model: Model, open: () -> Inferred<P>): Inferred<P> =
        opened.getOrPut(model) {
            val started = System.nanoTime()
            open().also { openNanos[model] = System.nanoTime() - started }
        } as Inferred<P>

    override fun close() {
        var failure: Throwable? = null
        for (port in opened.values) {
            try {
                (port as? Inferred.Done)?.value?.close()
            } catch (e: Exception) {
                failure?.addSuppressed(e) ?: run { failure = e }
            }
        }
        failure?.let { throw it }
    }
}

/** Deterministic: the same pixels and models give the same result. */
internal object PassRunner {
    fun decodeSide(pass: Pass): Int =
        when (pass) {
            is Pass.Encode -> pass.encoder.contract.width
            else -> WHOLE
        }

    fun run(pass: Pass, ports: PassPorts, pixels: Pixels, report: PassReport): PassResult =
        when (pass) {
            is Pass.Find -> faces(pass, ports, pixels, report)
            is Pass.Encode -> image(pass, ports, pixels, report)
            is Pass.Compare -> error("${pass.id.value} runs with Most accurate")
        }

    /**
     * Aligned and embedded from the whole photo, not the detector's input, so small faces in group photos
     * keep their detail.
     */
    private fun faces(pass: Pass.Find, ports: PassPorts, whole: Pixels, report: PassReport): PassResult {
        val detector = ports.detector(pass.finder).orElse { return failure(pass.finder, it) }
        val embedder = ports.embedder(pass.comparer).orElse { return failure(pass.comparer, it) }
        val input = report.time(Step.Input) { whole.scaledTo(pass.finder.contract.width) }
        val detection = report.time(Step.Detect) { detector.detect(input) }.orElse { return failure(pass.finder, it) }
        val found = detection.faces

        fun kept(faces: List<DerivedStore.Face>) =
            PassResult.Kept(DerivedStore.Result.Faces(faces, detection.best, pass.finder.key, pass.comparer.key))
        if (found.isEmpty()) return kept(emptyList())
        val side = pass.comparer.contract.width
        val template = Faces.arcface(side)
        val points = found.map { Align.pointsIn(whole, it) }
        val chips = report.time(Step.Chips) { points.map { Align.chip(whole, it, template, side) } }
        val raw = report.time(Step.Embed) { embedder.embedAll(chips) }.orElse { return failure(pass.comparer, it) }
        if (raw.size != found.size) return PassResult.PhotoFailed("${raw.size} vectors for ${found.size} faces")
        val faces =
            found.indices.map { i ->
                val norm = sqrt(raw[i].fold(0.0) { s, x -> s + x * x }).toFloat()
                if (!(norm > 0f) || !norm.isFinite()) return PassResult.PhotoFailed(NOT_FINITE)
                val f = found[i]
                val size = maxOf((f.right - f.left) * whole.width, (f.bottom - f.top) * whole.height).roundToInt()
                val quality = FaceQuality.of(points[i], template, size, f.score, chips[i], norm)
                stored(f, FloatArray(raw[i].size) { raw[i][it] / norm }, quality)
                    ?: return PassResult.PhotoFailed(NOT_FINITE)
            }
        return kept(faces)
    }

    /** One vector for the whole photo. */
    private fun image(pass: Pass.Encode, ports: PassPorts, image: Pixels, report: PassReport): PassResult {
        val encoder = ports.encoder(pass.encoder).orElse { return failure(pass.encoder, it) }
        val vector = report.time(Step.Encode) { encoder.encode(image) }.orElse { return failure(pass.encoder, it) }
        return if (vector.all(Float::isFinite)) {
            PassResult.Kept(DerivedStore.Result.Image(vector))
        } else {
            PassResult.PhotoFailed(NOT_FINITE)
        }
    }

    private fun failure(model: Model, f: Inferred.Failure): PassResult =
        when (f) {
            is Inferred.InputRejected -> PassResult.PhotoFailed(f.detail)
            is Inferred.ModelBroken -> PassResult.Unloadable(model, f.detail)
        }

    /** Null when a value isn't a number. */
    private fun stored(face: DetectedFace, vector: FloatArray, quality: FaceQuality): DerivedStore.Face? {
        val values =
            listOf(face.left, face.top, face.right, face.bottom, face.score) +
                face.keypoints.flatMap { listOf(it.x, it.y) }
        val measures = listOf(quality.sharpness, quality.yaw, quality.pitch)
        if (!(values + measures).all(Float::isFinite) || !vector.all(Float::isFinite)) return null

        fun t(v: Float) = (v * DerivedStore.Face.THOUSANDTHS).roundToInt().coerceIn(0, DerivedStore.Face.THOUSANDTHS)
        return DerivedStore.Face(
            t(minOf(face.left, face.right)),
            t(minOf(face.top, face.bottom)),
            t(maxOf(face.left, face.right)),
            t(maxOf(face.top, face.bottom)),
            face.keypoints.flatMap { listOf(t(it.x), t(it.y)) },
            vector,
            quality,
        )
    }

    /** A long side larger than any master: decoded whole. */
    private const val WHOLE = 1 shl 14

    private fun FaceEmbedder.embedAll(chips: List<Pixels>): Inferred<List<FloatArray>> {
        val vectors = ArrayList<FloatArray>(chips.size)
        for (batch in chips.chunked(EMBED_BATCH)) {
            when (val done = embed(batch)) {
                is Inferred.Done -> {
                    if (done.value.size != batch.size) {
                        return Inferred.InputRejected("${done.value.size} vectors for ${batch.size} faces")
                    }
                    vectors += done.value
                }

                is Inferred.Failure -> {
                    return done
                }
            }
        }
        return Inferred.Done(vectors)
    }

    /** The most chips one embed call takes: the embedder's memory grows with the batch, and its `sessionBytes` covers this many. */
    private const val EMBED_BATCH = 16

    private const val NOT_FINITE = "the model gave values that aren't numbers"
}
