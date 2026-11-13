// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.io.DocumentVersion
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException

enum class ItemKind(val wire: String, val version: Long) {
    Details("details", 1),

    Preview("preview", 1),
}

/**
 * One item in a pack: its [id] ([DataKey.itemId]), the content's [fingerprint], its [kind]
 * and [version], where it lies in the pack ([offset], [length], sealed), the [month] it was
 * taken, and the [hint] a device listing the same file matches with no read (its content
 * key: file ID, size, modified time; null when the writer had no listed file for it).
 */
data class IndexedItem(
    val id: String,
    val fingerprint: String,
    val kind: ItemKind,
    val version: Long,
    val offset: Long,
    val length: Long,
    val month: String,
    val hint: String?,
)

/** Immutable, read once by every device and kept; [md5] is the pack's as uploaded, checked against Drive's own. */
data class PackIndex(
    val pack: Logical,
    val bytes: Long,
    val md5: String,
    val at: Instant,
    val items: List<IndexedItem>,
) {
    fun encode(): ByteArray =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("readVersion", VERSION)
            .put("pack", pack.name)
            .put("bytes", bytes)
            .put("md5", md5)
            .put("at", at.toString())
            .put(
                "items",
                JSONArray(
                    items.map {
                        JSONObject()
                            .put("id", it.id)
                            .put("fingerprint", it.fingerprint)
                            .put("kind", it.kind.wire)
                            .put("version", it.version)
                            .put("offset", it.offset)
                            .put("length", it.length)
                            .put("month", it.month)
                            .putOpt("hint", it.hint)
                    },
                ),
            ).toString()
            .toByteArray()

    companion object {
        const val FORMAT = "lightview-pack-index"
        const val VERSION = 1

        fun decode(logical: Logical, plain: ByteArray): PackIndex? =
            try {
                val root = JSONObject(String(plain))
                val pack = Logical.parse(root.getString("pack"))
                if (root.optString("format") != FORMAT ||
                    DocumentVersion.of(root, VERSION, oldest = VERSION) != DocumentVersion.Readable ||
                    pack != Logical.pack(logical.stream, logical.n)
                ) {
                    null
                } else {
                    val items = root.getJSONArray("items")
                    PackIndex(
                        pack,
                        root.getLong("bytes"),
                        root.getString("md5"),
                        Instant.parse(root.getString("at")),
                        // An item of a kind this app doesn't know is left out: it can't use it.
                        (0 until items.length()).mapNotNull { i ->
                            val o = items.getJSONObject(i)
                            ItemKind.entries.firstOrNull { it.wire == o.getString("kind") }?.let { kind ->
                                IndexedItem(
                                    o.getString("id"),
                                    o.getString("fingerprint"),
                                    kind,
                                    o.getLong("version"),
                                    o.getLong("offset"),
                                    o.getLong("length"),
                                    o.getString("month"),
                                    o.optString("hint").ifEmpty { null },
                                )
                            }
                        },
                    )
                }
            } catch (_: JSONException) {
                null
            } catch (_: DateTimeParseException) {
                null
            }
    }
}
