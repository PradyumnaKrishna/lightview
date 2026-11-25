// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.catalog.openDerived
import `in`.onpy.lightview.engine.derived.db.DerivedDatabase
import java.io.File
import java.security.MessageDigest

val mbfProfile: FaceProfile =
    checkNotNull(
        ModelCatalog.RELEASE
            .packFor(Component.People)
            .model(Role.FaceEmbedder)
            .profile,
    )

fun testDerived(): DerivedDatabase = openDerived(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY))

fun fakeModelBytes(name: String): ByteArray = "fake model $name".toByteArray()

/**
 * A pack for [component] with the roles the real one has, each file fetched on its own
 * from [baseUrl] (a test server), pinned to [fakeModelBytes].
 */
fun fakePack(component: Component, baseUrl: String = "https://huggingface.co/fake/"): ModelPack {
    val real = ModelCatalog.RELEASE.packFor(component)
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

/** A catalog of [fakePack]s, one per component. */
fun fakeCatalog(baseUrl: String = "https://huggingface.co/fake/") =
    ModelCatalog(Component.entries.map { fakePack(it, baseUrl) })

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
 * @property broken roles whose model won't load.
 * @property crashOn the photos on which a model throws, standing in for a native crash
 *   that kills the process.
 * @property faceIn when set, who is in each photo: the vector its one face embeds to, or
 *   null for a photo with no face. Unset, every photo has one face of its own.
 */
class FakeRuntime(override val roles: Set<Role> = Role.entries.toSet()) : ModelRuntime {
    var broken: Set<Role> = emptySet()
    var crashOn: (Pixels) -> Boolean = { false }
    var faceIn: ((Pixels) -> FloatArray?)? = null

    // The embedder sees only chips; it embeds the face the detector last found.
    private var scripted: FloatArray? = null

    /** Photos the detector was run on. */
    var detected = 0
        private set

    var encoded = 0
        private set

    override fun faceDetector(pack: ModelPack, file: File): Inferred<FaceDetector> =
        load(Role.FaceDetector) {
            object : FaceDetector, Port(pack) {
                override fun detect(image: Pixels): Inferred<List<DetectedFace>> {
                    if (crashOn(image)) throw SimulatedModelCrash()
                    detected++
                    faceIn?.let { who ->
                        scripted = who(image) ?: return Inferred.Done(emptyList())
                    }
                    val eyes = listOf(DetectedFace.Point(0.4f, 0.4f), DetectedFace.Point(0.6f, 0.4f))
                    val rest =
                        listOf(
                            DetectedFace.Point(0.5f, 0.5f),
                            DetectedFace.Point(0.42f, 0.6f),
                            DetectedFace.Point(0.58f, 0.6f),
                        )
                    return Inferred.Done(listOf(DetectedFace(0.25f, 0.25f, 0.75f, 0.75f, eyes + rest, 0.9f)))
                }
            }
        }

    override fun faceEmbedder(pack: ModelPack, file: File): Inferred<FaceEmbedder> =
        load(Role.FaceEmbedder) {
            object : FaceEmbedder, Port(pack) {
                override fun embed(chips: List<Pixels>) =
                    Inferred.Done(
                        chips.map { chip ->
                            scripted?.let { v -> FloatArray(v.size) { v[it] * NORM } }
                                ?: vectorOf(chip, 512)
                        },
                    )
            }
        }

    override fun imageEncoder(pack: ModelPack, file: File): Inferred<ImageEncoder> =
        load(Role.ImageEncoder) {
            object : ImageEncoder, Port(pack) {
                override fun encode(image: Pixels): Inferred<FloatArray> {
                    if (crashOn(image)) throw SimulatedModelCrash()
                    encoded++
                    return Inferred.Done(vectorOf(image, 768))
                }
            }
        }

    private fun <P> load(role: Role, port: () -> P): Inferred<P> =
        if (role in broken) Inferred.ModelBroken("$role won't load") else Inferred.Done(port())

    private abstract class Port(override val pack: ModelPack) : ModelPort {
        override fun close() = Unit
    }

    private fun vectorOf(image: Pixels, size: Int): FloatArray {
        val seed = image.rgb.fold(17) { h, b -> h * 31 + b }
        return FloatArray(size) { ((seed + it * 7919) % 1000) / 1000f }
    }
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
