// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.io

import org.json.JSONObject

enum class DocumentVersion {
    /** This app reads it: older versions within its range are upgraded as read, unknown fields ignored. */
    Readable,

    Newer,

    /** Older than the oldest version this app still reads. */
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

        /** The user's words for a document a newer Light View made. */
        const val NEWER = "Made by a newer version of Light View; update the app first"
    }
}
