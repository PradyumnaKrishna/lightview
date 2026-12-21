// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import `in`.onpy.lightview.engine.common.EngineInternal
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/** A tokenizer must parse, so its file is the smallest SentencePiece model: the special and byte pieces. */
fun fakeModelBytes(name: String): ByteArray =
    if (name == "tokenizer.model") FAKE_TOKENIZER else "fake model $name".toByteArray()

private val FAKE_TOKENIZER: ByteArray by lazy {
    fun ByteArrayOutputStream.varint(value: Long) {
        var v = value
        while (v >= 0x80) {
            write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        write(v.toInt())
    }

    fun ByteArrayOutputStream.message(field: Int, body: ByteArrayOutputStream.() -> Unit) {
        val inner = ByteArrayOutputStream().apply(body).toByteArray()
        varint((field shl 3 or 2).toLong())
        varint(inner.size.toLong())
        write(inner)
    }

    fun ByteArrayOutputStream.number(field: Int, value: Long) {
        varint((field shl 3).toLong())
        varint(value)
    }

    val special = listOf("<pad>" to 3L, "<eos>" to 3L, "<bos>" to 3L, "<unk>" to 2L)
    val bytes = (0 until 256).map { "<0x%02X>".format(it) to 6L }
    ByteArrayOutputStream()
        .apply {
            (special + bytes).forEach { (piece, type) ->
                message(1) {
                    val text = piece.toByteArray()
                    varint((1 shl 3 or 2).toLong())
                    varint(text.size.toLong())
                    write(text)
                    number(3, type)
                }
            }
            message(2) {
                number(42, 1)
                number(43, 0)
            }
        }.toByteArray()
}

fun fakePack(real: ModelPack, baseUrl: String): ModelPack {
    val models =
        real.models.map {
            val bytes = fakeModelBytes(it.file)
            it.copy(sha256 = sha256(bytes), bytes = bytes.size.toLong())
        }
    return real.copy(
        downloads = models.map { ModelPack.Download.File(baseUrl + it.file, it.sha256, it.bytes, it.file) },
        models = models,
    )
}

/**
 * The release's packs that the fake plans use, faked: People's base pack and its two add-ons (the
 * standard refine pass's finder, Most accurate's comparer), then Photo search's image and text packs.
 */
fun fakeCatalog(baseUrl: String = "https://huggingface.co/fake/"): ModelCatalog {
    val real = ModelCatalog.RELEASE
    return ModelCatalog(
        listOf(
            ModelCatalog.SCRFD_500M,
            ModelCatalog.SCRFD_2_5G,
            ModelCatalog.ARCFACE_R50,
            ModelCatalog.SIGLIP2_IMAGE,
            ModelCatalog.SIGLIP2_TEXT,
        ).map { fakePack(real.packOf(real.model(it)), baseUrl) },
    )
}

@EngineInternal
fun Models.installFake(pack: ModelPack) {
    val staged = staging(pack)
    pack.models.forEach { File(staged, it.file).writeBytes(fakeModelBytes(it.file)) }
    check(install(pack, staged) == Models.Install.Installed)
}

fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        "%02x".format(it)
    }

/**
 * Vectors come from the pixels the models see, so the same photo always gives the same result.
 *
 * @property faceIn who is in each photo, null there for no face; unset, every photo has its own face.
 */
class FakeRuntime(override val roles: Set<Role> = Role.entries.toSet()) : ModelRuntime {
    var broken: (Model) -> Boolean = { false }
    var crashOn: (Pixels) -> Boolean = { false }
    var faceIn: ((Pixels) -> FloatArray?)? = null
    var sees: ((Model, Pixels) -> Detection?)? = null
    var embeds: ((Model, Pixels) -> FloatArray?)? = null
    var encodes: ((Pixels) -> FloatArray)? = null
    var reads: (IntArray) -> FloatArray = { ids -> FloatArray(768) { ((ids.sum() + it * 7919) % 1000) / 1000f } }

    // The embedder sees only chips; it embeds the face the detector last found.
    private var scripted: FloatArray? = null

    val ran = mutableListOf<Pair<Model, Pixels>>()

    val embedCalls = mutableListOf<List<Pixels>>()

    val closed = mutableListOf<Model>()

    val detected get() = ran.size

    var encoded = 0
        private set

    override fun faceDetector(model: Model, file: File): Inferred<FaceDetector> =
        load(model) {
            object : FaceDetector, Port(model) {
                override fun detect(image: Pixels): Inferred<Detection> {
                    if (crashOn(image)) throw SimulatedModelCrash()
                    ran += model to image
                    sees?.invoke(model, image)?.let { return Inferred.Done(it) }
                    faceIn?.let { who ->
                        scripted = who(image) ?: return Inferred.Done(Detection(emptyList(), 0f))
                    }
                    val eyes = listOf(DetectedFace.Point(0.4f, 0.4f), DetectedFace.Point(0.6f, 0.4f))
                    val rest =
                        listOf(
                            DetectedFace.Point(0.5f, 0.5f),
                            DetectedFace.Point(0.42f, 0.6f),
                            DetectedFace.Point(0.58f, 0.6f),
                        )
                    return Inferred.Done(
                        Detection(listOf(DetectedFace(0.25f, 0.25f, 0.75f, 0.75f, eyes + rest, 0.9f)), 0.9f),
                    )
                }
            }
        }

    override fun faceEmbedder(model: Model, file: File): Inferred<FaceEmbedder> =
        load(model) {
            object : FaceEmbedder, Port(model) {
                override fun embed(chips: List<Pixels>): Inferred<List<FloatArray>> {
                    embedCalls += chips
                    return Inferred.Done(
                        chips.map { chip ->
                            embeds?.invoke(model, chip)
                                ?: scripted?.let { v -> FloatArray(v.size) { v[it] * NORM } }
                                ?: vectorOf(chip, 512)
                        },
                    )
                }
            }
        }

    override fun imageEncoder(model: Model, file: File): Inferred<ImageEncoder> =
        load(model) {
            object : ImageEncoder, Port(model) {
                override fun encode(image: Pixels): Inferred<FloatArray> {
                    if (crashOn(image)) throw SimulatedModelCrash()
                    encoded++
                    return Inferred.Done(encodes?.invoke(image) ?: vectorOf(image, 768))
                }
            }
        }

    override fun textEncoder(model: Model, file: File): Inferred<TextEncoder> =
        load(model) {
            object : TextEncoder, Port(model) {
                override fun encode(ids: IntArray): Inferred<FloatArray> = Inferred.Done(reads(ids))
            }
        }

    private fun <P> load(model: Model, port: () -> P): Inferred<P> =
        if (broken(model)) Inferred.ModelBroken("${model.name} won't load") else Inferred.Done(port())

    private abstract inner class Port(override val model: Model) : ModelPort {
        override fun close() {
            closed += model
        }
    }

    private fun vectorOf(image: Pixels, size: Int): FloatArray {
        val seed = image.rgb.fold(17) { h, b -> h * 31 + b }
        return FloatArray(size) { ((seed + it * 7919) % 1000) / 1000f }
    }
}

/** The box is in fractions of the image. */
fun fakeFace(left: Float, top: Float, right: Float, bottom: Float, score: Float = 0.9f): DetectedFace {
    val w = right - left
    val h = bottom - top

    fun at(x: Float, y: Float) = DetectedFace.Point(left + w * x, top + h * y)
    return DetectedFace(
        left,
        top,
        right,
        bottom,
        listOf(at(0.3f, 0.35f), at(0.7f, 0.35f), at(0.5f, 0.55f), at(0.35f, 0.75f), at(0.65f, 0.75f)),
        score,
    )
}

/** A clear face's length before normalising, as the quality bars see it. */
private const val NORM = 30f

class SimulatedModelCrash : Error("simulated model crash")

/** A [side] of a few hundred makes the fake runtime's faces large enough to group. */
class FakePixelDecoder(private val side: Int = 8) : PixelDecoder {
    override fun decode(master: File, longSide: Int): Pixels? {
        if (!master.isFile) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(master.readBytes())
        return Pixels(side, side, ByteArray(side * side * 3) { digest[it % digest.size] })
    }
}
