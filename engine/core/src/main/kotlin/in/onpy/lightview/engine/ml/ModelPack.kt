// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

/**
 * A smart feature the user turns on or off on this phone, each with its own download and
 * licence. What a component finds in photos is [analysis]'s.
 */
enum class Component(val id: String, val analysis: AnalysisKind) {
    /** Finds faces and groups them by person. */
    People("people", AnalysisKind.Faces),

    /** Finds photos by what is in them. */
    PhotoSearch("photoSearch", AnalysisKind.Image),
    ;

    companion object {
        fun of(id: String): Component? = entries.firstOrNull { it.id == id }
    }
}

enum class AnalysisKind(val dbValue: String) {
    /** Faces: boxes, keypoints, scores and one vector each. */
    Faces("faces"),

    Image("image"),
    ;

    companion object {
        fun of(value: String): AnalysisKind? = entries.firstOrNull { it.dbValue == value }
    }
}

enum class Role { FaceDetector, FaceEmbedder, ImageEncoder }

/**
 * A component's models as one release of Light View pins them: where each file comes
 * from, its SHA-256 and size, and the contract the core relies on. Data only; [ModelCatalog]
 * holds the packs this release offers.
 *
 * A pack is installed only when every one of its [models] is present and matches its
 * hash ([Models]). Changing a file, its contract, or what our code does with its output
 * means a new [version], which re-derives that component's analysis from kept previews.
 *
 * @property id stable across versions, safe as a folder name.
 * @property downloads what is fetched: each a model file itself, or a zip holding several.
 * @property models the files the runtime loads, by name in the pack's folder.
 */
data class ModelPack(
    val id: String,
    val version: Int,
    val component: Component,
    val downloads: List<Download>,
    val models: List<Model>,
    val licence: Licence,
) {
    init {
        require(id.matches(SAFE_NAME)) { "Pack id $id is not a safe folder name" }
        require(models.isNotEmpty() && downloads.isNotEmpty()) { "Pack $id has nothing to download" }
        require(models.map { it.file }.toSet().size == models.size) { "Pack $id names a file twice" }
        val zipped = downloads.filterIsInstance<Download.Zip>().flatMap { it.holds }
        val direct = downloads.filterIsInstance<Download.File>().map { it.file }
        require((zipped + direct).sorted() == models.map { it.file }.sorted()) {
            "Pack $id: its downloads must give exactly its models"
        }
        downloads.filterIsInstance<Download.File>().forEach { d ->
            require(models.single { it.file == d.file }.sha256 == d.sha256) { "Pack $id: ${d.file}'s hash differs" }
        }
    }

    /** Bytes to download. */
    val downloadBytes: Long get() = downloads.sumOf { it.bytes }

    /** Bytes the installed files take. */
    val installedBytes: Long get() = models.sumOf { it.bytes }

    fun model(role: Role): Model = models.single { it.role == role }

    /**
     * What the Analysis stage's results with this pack are derived from: the pack and our
     * own pre-processing version [prep] for its kind (`Derivations`). Results stored under
     * another key are re-derived.
     */
    fun derivation(prep: Long): String = "$id@$version/$prep"

    sealed interface Download {
        val url: String
        val sha256: String
        val bytes: Long

        /** The model file [file] itself. */
        data class File(
            override val url: String,
            override val sha256: String,
            override val bytes: Long,
            val file: String,
        ) : Download

        data class Zip(
            override val url: String,
            override val sha256: String,
            override val bytes: Long,
            val holds: List<String>,
        ) : Download
    }

    /** One model file and what the core relies on to use it; a [Role.FaceEmbedder] has its [profile]. */
    data class Model(
        val role: Role,
        val file: String,
        val sha256: String,
        val bytes: Long,
        val contract: Contract,
        val profile: FaceProfile? = null,
    ) {
        init {
            require(file.matches(SAFE_NAME)) { "Model file $file is not a safe file name" }
            require(sha256.matches(SHA256)) { "Model $file: not a SHA-256: $sha256" }
            require(
                (profile != null) == (role == Role.FaceEmbedder),
            ) { "Model $file: a profile goes with a face embedder" }
        }
    }

    /**
     * Each channel is fed as (value − [mean]) / [std] from 0–255 RGB, channels first; [dimension] is 0
     * for a detector.
     */
    data class Contract(
        val input: String,
        val width: Int,
        val height: Int,
        val mean: Float,
        val std: Float,
        val outputs: List<String>,
        val dimension: Int,
    )

    /** Its terms bind whoever fetches the files, so with [needsConsent] the user accepts it on each phone first. */
    data class Licence(val name: String, val url: String, val text: String, val needsConsent: Boolean)

    companion object {
        private val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
        private val SHA256 = Regex("[0-9a-f]{64}")
    }
}
