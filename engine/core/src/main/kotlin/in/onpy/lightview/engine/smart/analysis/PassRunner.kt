// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.DetectedFace
import `in`.onpy.lightview.engine.models.FaceEmbedder
import `in`.onpy.lightview.engine.models.Inferred
import `in`.onpy.lightview.engine.models.Model
import `in`.onpy.lightview.engine.models.ModelPort
import `in`.onpy.lightview.engine.models.ModelRuntime
import `in`.onpy.lightview.engine.models.Pixels
import `in`.onpy.lightview.engine.models.orElse
import `in`.onpy.lightview.engine.smart.derived.DerivedStore
import `in`.onpy.lightview.engine.smart.derived.UnitVector
import java.io.File
import kotlin.math.roundToInt

internal sealed interface PassResult {
    data class Kept(val result: DerivedStore.Result) : PassResult

    data class PhotoFailed(val detail: String) : PassResult

    data object Missing : PassResult

    data object Unavailable : PassResult

    data class Unloadable(val model: Model, val detail: String) : PassResult
}

/** Used from one thread at a time. */
internal class PassPorts(
    private val runtime: ModelRuntime,
    private val files: Map<Model, File>,
    private val towers: Towers,
) : AutoCloseable {
    private val opened = mutableMapOf<Model, Inferred<ModelPort>>()
    private val openNanos = mutableMapOf<Model, Long>()
    private var lease: AutoCloseable? = null

    fun unopened(pass: Pass): List<Model> = pass.models.filter { it !in opened }

    /** An image pass may go on: these ports hold a lease and the text tower isn't waiting for it. */
    fun mayEncode(): Boolean {
        if (lease == null) lease = towers.lease()
        return lease != null && !towers.textHolds
    }

    /** Since this was last asked: ports outlive a slice. */
    fun takeOpenMillis(): Map<String, Long> =
        openNanos.entries.associate { it.key.name to it.value / 1_000_000 }.also { openNanos.clear() }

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
        lease?.close()
        lease = null
        failure?.let { throw it }
    }
}

/** Deterministic: the same pixels and models give the same result. */
internal object PassRunner {
    fun decodeSide(pass: Pass): Int =
        when (pass) {
            is Pass.Encode -> pass.encoder.image.width
            else -> WHOLE
        }

    /** @param points keypoints in thousandths by face ID, read only by a compare pass. */
    fun run(
        pass: Pass,
        ports: PassPorts,
        pixels: Pixels,
        report: PassReport,
        points: () -> Map<Long, List<Int>> = ::emptyMap,
    ): PassResult =
        when (pass) {
            is Pass.Find -> faces(pass, ports, pixels, report)
            is Pass.Compare -> compare(pass, ports, pixels, points(), report)
            is Pass.Encode -> image(pass, ports, pixels, report)
        }

    /**
     * Aligned and embedded from the whole photo, not the detector's input, so small faces in group photos
     * keep their detail.
     */
    private fun faces(pass: Pass.Find, ports: PassPorts, whole: Pixels, report: PassReport): PassResult {
        val detector = ports.detector(pass.finder).orElse { return failure(pass.finder, it) }
        val embedder = ports.embedder(pass.comparer).orElse { return failure(pass.comparer, it) }
        val input = report.time(Step.Input) { whole.scaledTo(pass.finder.image.width) }
        val detection = report.time(Step.Detect) { detector.detect(input) }.orElse { return failure(pass.finder, it) }
        val found = detection.faces

        fun kept(faces: List<DerivedStore.Face>) =
            PassResult.Kept(DerivedStore.Result.Faces(faces, detection.best, pass.finder.key, pass.comparer.key))
        if (found.isEmpty()) return kept(emptyList())
        val side = pass.comparer.image.width
        val template = Faces.arcface(side)
        val points = found.map { Align.pointsIn(whole, it) }
        val chips = report.time(Step.Chips) { points.map { Align.chip(whole, it, template, side) } }
        val raw = report.time(Step.Embed) { embedder.embedAll(chips) }.orElse { return failure(pass.comparer, it) }
        val faces =
            found.indices.map { i ->
                val (vector, norm) = UnitVector.of(raw[i]) ?: return PassResult.PhotoFailed(NOT_FINITE)
                val f = found[i]
                val size = maxOf((f.right - f.left) * whole.width, (f.bottom - f.top) * whole.height).roundToInt()
                val quality = FaceQuality.of(points[i], template, size, f.score, chips[i], norm)
                stored(f, vector.values, quality) ?: return PassResult.PhotoFailed(NOT_FINITE)
            }
        return kept(faces)
    }

    /** A face whose keypoints round to one point can't be aligned and is skipped. */
    private fun compare(
        pass: Pass.Compare,
        ports: PassPorts,
        whole: Pixels,
        points: Map<Long, List<Int>>,
        report: PassReport,
    ): PassResult {
        val embedder = ports.embedder(pass.comparer).orElse { return failure(pass.comparer, it) }
        val side = pass.comparer.image.width
        val template = Faces.arcface(side)
        val aligned =
            points
                .mapValues { (_, p) ->
                    List(DetectedFace.KEYPOINTS) {
                        DetectedFace.Point(
                            p[2 * it].toFloat() * whole.width / DerivedStore.Face.THOUSANDTHS,
                            p[2 * it + 1].toFloat() * whole.height / DerivedStore.Face.THOUSANDTHS,
                        )
                    }
                }.filterValues { it.distinct().size > 1 }
        val chips = report.time(Step.Chips) { aligned.values.map { Align.chip(whole, it, template, side) } }
        val raw = report.time(Step.Embed) { embedder.embedAll(chips) }.orElse { return failure(pass.comparer, it) }
        val vectors =
            aligned.keys.zip(raw).associate { (id, v) ->
                val (vector, norm) = UnitVector.of(v) ?: return PassResult.PhotoFailed(NOT_FINITE)
                id to DerivedStore.Embedded(vector.values, norm)
            }
        return PassResult.Kept(DerivedStore.Result.Vectors(pass.comparer.key, points, vectors))
    }

    /** The whole photo squeezed to the encoder's square, as its quality was measured. */
    private fun image(pass: Pass.Encode, ports: PassPorts, image: Pixels, report: PassReport): PassResult {
        val encoder = ports.encoder(pass.encoder).orElse { return failure(pass.encoder, it) }
        val contract = pass.encoder.image
        val input = report.time(Step.Input) { image.stretchedTo(contract.width, contract.height) }
        val raw = report.time(Step.Encode) { encoder.encode(input) }.orElse { return failure(pass.encoder, it) }
        val (vector, _) = UnitVector.of(raw) ?: return PassResult.PhotoFailed(NOT_FINITE)
        return PassResult.Kept(DerivedStore.Result.Image(vector, pass.set))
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
        if (!(values + measures).all(Float::isFinite)) return null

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
