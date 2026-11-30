// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

enum class Component(val id: String) {
    People("people"),

    PhotoSearch("photoSearch"),
    ;

    companion object {
        fun of(id: String): Component? = entries.firstOrNull { it.id == id }
    }
}

enum class AnalysisKind(val dbValue: String) {
    Faces("faces"),

    Image("image"),
    ;

    companion object {
        fun of(value: String): AnalysisKind? = entries.firstOrNull { it.dbValue == value }
    }
}

enum class Role { FaceDetector, FaceEmbedder, ImageEncoder }

/**
 * A pack is installed only when every model is present and matches its hash. Changing a file, its
 * contract, or what our code does with its output means a new [version].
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
        val entries = downloads.filterIsInstance<Download.ZipEntry>()
        require((zipped + direct + entries.map { it.file }).sorted() == models.map { it.file }.sorted()) {
            "Pack $id: its downloads must give exactly its models"
        }
        downloads.filterIsInstance<Download.File>().forEach { d ->
            require(models.single { it.file == d.file }.sha256 == d.sha256) { "Pack $id: ${d.file}'s hash differs" }
        }
        entries.forEach { d ->
            val model = models.single { it.file == d.file }
            require(model.sha256 == d.sha256 && model.bytes == d.bytes) { "Pack $id: ${d.file}'s pin differs" }
        }
    }

    /** Bytes to download. */
    val downloadBytes: Long get() = downloads.sumOf { (it as? Download.ZipEntry)?.compressed ?: it.bytes }

    /** Bytes the installed files take. */
    val installedBytes: Long get() = models.sumOf { it.bytes }

    fun model(role: Role): Model = models.single { it.role == role }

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

        /**
         * [sha256] and [bytes] pin the file itself, the trust anchor; [compressed] is shown to the user
         * before any request and checked against the central directory.
         */
        data class ZipEntry(
            val entry: String,
            override val sha256: String,
            override val bytes: Long,
            val zip: Zip,
            val compressed: Long,
        ) : Download {
            override val url: String get() = zip.url

            val file: String get() = entry.substringAfterLast('/')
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
}

private val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
private val SHA256 = Regex("[0-9a-f]{64}")

/** Changes whenever the file's bytes do. */
@JvmInline
value class ModelKey(val value: String) {
    val model: String get() = value.substringBefore(':')
}

/** [name] is the logical model, which no pack or version changes; [sessionBytes] is what an open session needs. */
data class Model(
    val role: Role,
    val name: String,
    val file: String,
    val sha256: String,
    val bytes: Long,
    val contract: ModelPack.Contract,
    val profile: FaceProfile? = null,
    val sessionBytes: Long = 0,
) {
    init {
        require(name.matches(SAFE_NAME)) { "Model name $name is not a safe name" }
        require(file.matches(SAFE_NAME)) { "Model file $file is not a safe file name" }
        require(sha256.matches(SHA256)) { "Model $file: not a SHA-256: $sha256" }
        require(
            (profile != null) == (role == Role.FaceEmbedder),
        ) { "Model $file: a profile goes with a face embedder" }
    }

    val key: ModelKey get() = ModelKey("$name:${sha256.take(8)}")
}
