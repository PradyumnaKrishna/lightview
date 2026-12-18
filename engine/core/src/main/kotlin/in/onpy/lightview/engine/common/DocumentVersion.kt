// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common
import org.json.JSONObject

enum class DocumentVersion {
    /** Unknown fields are ignored. */
    Readable,

    Newer,

    /** Refused, never converted. */
    Older,

    ;

    companion object {
        /** A document without `readVersion` predates it and needs its own version. */
        fun of(root: JSONObject, current: Int, oldest: Int): DocumentVersion {
            val version = root.optInt("version", -1)
            val readVersion = root.optInt("readVersion", version)
            return when {
                readVersion > current -> Newer
                version < oldest -> Older
                else -> Readable
            }
        }
    }
}
