// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

enum class Component(val id: String) {
    People("people"),

    PhotoSearch("photoSearch"),
}

enum class AnalysisKind(val dbValue: String) {
    Faces("faces"),

    Image("image"),
}

enum class Role { FaceDetector, FaceEmbedder, ImageEncoder, TextEncoder, Tokenizer }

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
        require(downloads.map { it.file }.sorted() == models.map { it.file }.sorted()) {
            "Pack $id: its downloads must give exactly its models"
        }
        downloads.forEach { d ->
            val model = models.single { it.file == d.file }
            require(model.sha256 == d.sha256 && model.bytes == d.bytes) { "Pack $id: ${d.file}'s pin differs" }
        }
    }

    val downloadBytes: Long get() = downloads.sumOf { it.bytes }

    val installedBytes: Long get() = models.sumOf { it.bytes }

    fun model(role: Role): Model = models.single { it.role == role }

    /** [sha256] and [bytes] pin the file; [urls] are tried in order. */
    data class Download(val urls: List<String>, val sha256: String, val bytes: Long, val file: String) {
        constructor(url: String, sha256: String, bytes: Long, file: String) : this(listOf(url), sha256, bytes, file)

        init {
            require(urls.isNotEmpty()) { "Download $file needs at least one URL" }
        }
    }

    sealed interface Contract {
        enum class Layout { Nchw, Nhwc }

        /**
         * Each channel is fed as (value − mean) / std from 0–255 RGB, in [layout], with [pad] filling the
         * canvas outside the image; [dimension] is 0 for a detector. Per-channel means and standard
         * deviations, when present, have one value per RGB channel; otherwise [mean] and [std] apply to all.
         */
        data class Image(
            val input: String,
            val width: Int,
            val height: Int,
            val mean: Float,
            val std: Float,
            val outputs: List<String>,
            val dimension: Int,
            val layout: Layout = Layout.Nchw,
            val pad: Int = 0,
            val meanChannels: List<Float>? = null,
            val stdChannels: List<Float>? = null,
        ) : Contract {
            init {
                require(pad in 0..255) { "Pad byte out of range: $pad" }
                require((meanChannels ?: stdChannels) == null || meanChannels?.size == stdChannels?.size) {
                    "Mean and std channels must have the same length"
                }
                require(meanChannels == null || meanChannels.size == 3) { "Expected three channel means" }
                require(stdChannels == null || stdChannels.size == 3) { "Expected three channel stds" }
            }

            fun meanOf(channel: Int): Float = meanChannels?.get(channel) ?: mean

            fun stdOf(channel: Int): Float = stdChannels?.get(channel) ?: std
        }

        /** Exactly [length] token IDs in; [output] is the pooled vector of [dimension] values. */
        data class Text(val input: String, val length: Int, val output: String, val dimension: Int) : Contract

        /** Read by the core, never by a runtime. */
        data object Vocabulary : Contract
    }

    data class Licence(val name: String, val url: String, val text: String)
}

private val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
private val SHA256 = Regex("[0-9a-f]{64}")

/** Changes whenever the file's bytes do. */
@JvmInline
value class ModelKey(val value: String) {
    val model: String get() = value.substringBefore(':')
}

enum class Accelerator { Gpu }

/**
 * [name] is the logical model, which no pack or version changes; [sessionBytes] is what an open session needs.
 * [accelerator] is what it may run on besides the CPU (analysis's Device decides whether it does).
 */
data class Model(
    val role: Role,
    val name: String,
    val file: String,
    val sha256: String,
    val bytes: Long,
    val contract: ModelPack.Contract,
    val sessionBytes: Long = 0,
    val accelerator: Accelerator? = null,
) {
    init {
        require(name.matches(SAFE_NAME)) { "Model name $name is not a safe name" }
        require(file.matches(SAFE_NAME)) { "Model file $file is not a safe file name" }
        require(sha256.matches(SHA256)) { "Model $file: not a SHA-256: $sha256" }
        val expected =
            when (role) {
                Role.TextEncoder -> ModelPack.Contract.Text::class
                Role.Tokenizer -> ModelPack.Contract.Vocabulary::class
                Role.FaceDetector, Role.FaceEmbedder, Role.ImageEncoder -> ModelPack.Contract.Image::class
            }
        require(expected.isInstance(contract)) { "Model $file: a $role takes a ${expected.simpleName} contract" }
    }

    val key: ModelKey get() = ModelKey("$name:${sha256.take(8)}")

    val image: ModelPack.Contract.Image get() = contract as ModelPack.Contract.Image

    val text: ModelPack.Contract.Text get() = contract as ModelPack.Contract.Text
}
