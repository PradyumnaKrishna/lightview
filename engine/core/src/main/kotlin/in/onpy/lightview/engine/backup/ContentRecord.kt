// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import `in`.onpy.lightview.engine.user.Fingerprint
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * @property file where the writer last listed the content: a hint for matching, never its identity.
 * @property blocks indexes of the header blocks in `header.bin`, in order.
 * @property tags the tag dump, when `tags.gz` is present.
 * @property thumbnail how `thumbnail.webp` was made, when present.
 * @property preview the preview (`preview.webp` when [Preview.width] is set) or why none could be made.
 * @property ignored problems the user ignores for this content: `metadata`, `master`.
 */
data class ContentRecord(
    val fingerprint: Fingerprint,
    val size: Long,
    val file: File? = null,
    val blocks: List<Long> = emptyList(),
    val tags: Tags? = null,
    val thumbnail: Thumbnail? = null,
    val preview: Preview? = null,
    val ignored: Set<String> = emptySet(),
) {
    data class File(val source: String, val id: String, val name: String, val folder: String, val modifiedAt: Long)

    data class Tags(val extractor: Long, val error: String?)

    data class Thumbnail(val tier: String, val version: Long)

    data class Preview(val version: Long, val decoder: Long, val width: Long?, val height: Long?, val failure: String?)

    fun encode(): String =
        JSONObject()
            .put("fingerprint", fingerprint.hex)
            .put("size", size)
            .apply {
                file?.let {
                    put(
                        "file",
                        JSONObject()
                            .put("source", it.source)
                            .put("id", it.id)
                            .put("name", it.name)
                            .put("folder", it.folder)
                            .put("modifiedAt", it.modifiedAt),
                    )
                }
                if (blocks.isNotEmpty()) put("header", JSONObject().put("blocks", JSONArray(blocks)))
                tags?.let {
                    put(
                        "tags",
                        JSONObject().put("extractor", it.extractor).put(
                            "error",
                            it.error ?: JSONObject.NULL,
                        ),
                    )
                }
                thumbnail?.let { put("thumbnail", JSONObject().put("tier", it.tier).put("version", it.version)) }
                preview?.let {
                    put(
                        "preview",
                        JSONObject()
                            .put("version", it.version)
                            .put("decoder", it.decoder)
                            .putOpt("width", it.width)
                            .putOpt("height", it.height)
                            .put("failure", it.failure ?: JSONObject.NULL),
                    )
                }
                if (ignored.isNotEmpty()) put("ignored", JSONArray(ignored.sorted()))
            }.toString()

    companion object {
        /** Null when damaged; unknown fields are ignored. */
        fun decode(text: String): ContentRecord? =
            try {
                val root = JSONObject(text)
                ContentRecord(
                    fingerprint = Fingerprint.parse(root.getString("fingerprint")) ?: return null,
                    size = root.getLong("size"),
                    file =
                        root.optJSONObject("file")?.let {
                            File(
                                it.getString("source"),
                                it.getString("id"),
                                it.optString("name"),
                                it.optString("folder"),
                                it.getLong("modifiedAt"),
                            )
                        },
                    blocks =
                        root.optJSONObject("header")?.optJSONArray("blocks")?.let { all ->
                            (0 until all.length()).map { all.getLong(it) }
                        } ?: emptyList(),
                    tags = root.optJSONObject("tags")?.let { Tags(it.getLong("extractor"), it.text("error")) },
                    thumbnail =
                        root
                            .optJSONObject(
                                "thumbnail",
                            )?.let { Thumbnail(it.getString("tier"), it.getLong("version")) },
                    preview =
                        root.optJSONObject("preview")?.let {
                            Preview(
                                version = it.getLong("version"),
                                decoder = it.getLong("decoder"),
                                width = if (it.has("width")) it.getLong("width") else null,
                                height = if (it.has("height")) it.getLong("height") else null,
                                failure = it.text("failure"),
                            )
                        },
                    ignored =
                        root.optJSONArray("ignored")?.let { all ->
                            (0 until all.length()).map { all.getString(it) }.toSet()
                        }
                            ?: emptySet(),
                )
            } catch (_: JSONException) {
                null
            }

        private fun JSONObject.text(name: String): String? = if (isNull(name)) null else getString(name)
    }
}
