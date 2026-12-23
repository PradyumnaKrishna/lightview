// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models

import `in`.onpy.lightview.engine.common.parsedOrNull
import `in`.onpy.lightview.engine.common.strings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parses a Hugging Face `preprocessor_config.json` into an image [ModelPack.Contract.Image].
 *
 * Means and standard deviations are accepted on the `[0, 1]` scale and converted to `[0, 255]` whenever
 * rescaling is enabled (`do_rescale` true, or `rescale_factor` present without `do_rescale: false`).
 */
object PreprocessorConfig {
    fun parse(json: String): ModelPack.Contract.Image? = parsedOrNull { fromJson(JSONObject(json)) }

    fun parse(config: JSONObject): ModelPack.Contract.Image? = parsedOrNull { fromJson(config) }

    internal fun fromJson(config: JSONObject): ModelPack.Contract.Image {
        val (width, height) = size(config.get("size"))
        val rescales =
            if (config.has("do_rescale")) {
                config.getBoolean("do_rescale")
            } else {
                config.has("rescale_factor")
            }
        val factor =
            if (rescales) {
                config.optDouble("rescale_factor", 1.0 / 255.0).toFloat().also {
                    require(it.isFinite() && it > 0f) { "Invalid rescale_factor: $it" }
                }
            } else {
                1f
            }
        val mean = values(config, "image_mean", default = 0.5f).map { it / factor }
        val std = values(config, "image_std", default = 0.5f).map { it / factor }
        require(std.all { it.isFinite() && it != 0f }) { "Invalid image_std" }
        require(mean.all(Float::isFinite)) { "Invalid image_mean" }
        val layout = layout(config.optString("data_format", "channels_first"))
        val pad = config.optInt("pad_value", 0)
        require(pad in 0..255) { "Pad byte out of range: $pad" }
        val input = config.optString("input", "input")
        require(input.isNotBlank()) { "Empty input name" }
        val outputs =
            if (config.has("outputs")) {
                config.getJSONArray("outputs").strings().filter { it.isNotBlank() }
            } else {
                emptyList()
            }
        val dimension = config.optInt("dimension", 0)
        require(dimension >= 0) { "Invalid dimension: $dimension" }
        return ModelPack.Contract.Image(
            input = input,
            width = width,
            height = height,
            mean = mean.first(),
            std = std.first(),
            outputs = outputs,
            dimension = dimension,
            layout = layout,
            pad = pad,
            meanChannels = mean.takeIf { it.distinct().size > 1 },
            stdChannels = std.takeIf { it.distinct().size > 1 },
        )
    }

    private fun size(value: Any): Pair<Int, Int> =
        when (value) {
            is JSONObject -> {
                val width = value.getInt("width")
                val height = value.getInt("height")
                require(width > 0 && height > 0) { "Empty size: ${width}x$height" }
                width to height
            }

            is JSONArray -> {
                require(value.length() == 2) { "size array needs [width, height]" }
                val width = value.getInt(0)
                val height = value.getInt(1)
                require(width > 0 && height > 0) { "Empty size: ${width}x$height" }
                width to height
            }

            is Number -> {
                val side = value.toInt()
                require(side > 0) { "Empty size: $side" }
                side to side
            }

            else -> {
                error("Malformed size: $value")
            }
        }

    private fun values(config: JSONObject, name: String, default: Float): List<Float> {
        if (!config.has(name)) return listOf(default)
        return when (val value = config.get(name)) {
            is Number -> {
                val single = value.toFloat()
                require(single.isFinite()) { "Invalid $name: $single" }
                listOf(single)
            }

            is JSONArray -> {
                require(value.length() in setOf(1, 3)) { "$name needs one or three values" }
                List(value.length()) { index ->
                    val single = value.getDouble(index).toFloat()
                    require(single.isFinite()) { "Invalid $name: $single" }
                    single
                }
            }

            else -> {
                error("Malformed $name: $value")
            }
        }
    }

    private fun layout(format: String): ModelPack.Contract.Layout =
        when (format.trim().lowercase().replace("-", "_")) {
            "channels_first", "nchw" -> ModelPack.Contract.Layout.Nchw
            "channels_last", "nhwc" -> ModelPack.Contract.Layout.Nhwc
            else -> error("Unknown data_format: $format")
        }
}
