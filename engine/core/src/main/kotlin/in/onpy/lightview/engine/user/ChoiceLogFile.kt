// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

/**
 * A choices export: the user's whole log of choices, so importing it on another
 * phone, or again, merges logs (re-importing adds nothing) and the newest change wins.
 * Always written inside the backup envelope: it names hidden items.
 *
 * ```
 * {"format": "lightview-choice-log", "version": 1, "exportedAt": "2026-11-05T10:00:00Z",
 *  "ops": [{"id": "…", "at": 1761559200000, "n": 0, "origin": "…", "subject": "<fingerprint or album ID>",
 *           "field": "favorite", "item": "", "value": "1"}],
 *  "files": {"<fingerprint>": {"name": "IMG_1.jpg", "folder": "2025/goa", "size": 123}}}
 * ```
 *
 * The exports written before the log are [UserStateFile]s,
 * read only for moving across, and deprecated.
 */
object ChoiceLogFile {
    const val FORMAT = "lightview-choice-log"
    const val VERSION = 1

    fun encode(ops: List<UserData.LoggedOp>, files: Map<Fingerprint, FileHint>, exportedAt: Instant): String =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("exportedAt", exportedAt.toString())
            .put(
                "ops",
                JSONArray(
                    ops.map {
                        JSONObject()
                            .put("id", it.id)
                            .put("at", it.at)
                            .put("n", it.n)
                            .put("origin", it.origin)
                            .put("subject", it.subject)
                            .put("field", it.field)
                            .put("item", it.item)
                            .put("value", it.value ?: JSONObject.NULL)
                    },
                ),
            ).put(
                "files",
                JSONObject().also { all ->
                    files.forEach { (fingerprint, hint) ->
                        all.put(
                            fingerprint.hex,
                            JSONObject().put("name", hint.name).put("folder", hint.folder).put("size", hint.size),
                        )
                    }
                },
            ).toString()

    sealed interface Decoded {
        /** [skipped] operations were malformed and left out. */
        data class Valid(val ops: List<UserData.LoggedOp>, val skipped: Int) : Decoded

        /** A choices log, but not one this version can read, or not JSON at all. */
        data class Invalid(val reason: String) : Decoded

        /** Another kind of file (an export from before the log is a [UserStateFile]). */
        data object NotALog : Decoded
    }

    fun decode(text: String): Decoded {
        val root =
            try {
                JSONObject(text)
            } catch (_: JSONException) {
                return Decoded.NotALog
            }
        if (root.optString("format") != FORMAT) return Decoded.NotALog
        val version = root.optInt("version", -1)
        if (version != VERSION) return Decoded.Invalid("Made by a newer version of Light View (format $version)")
        val array = root.optJSONArray("ops") ?: return Decoded.Invalid("No choices in the file")
        var skipped = 0
        val ops =
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i)
                val id = o?.optString("id").orEmpty()
                val subject = o?.optString("subject").orEmpty()
                val field = o?.optString("field").orEmpty()
                if (o == null || id.isEmpty() || subject.isEmpty() || field.isEmpty() || !o.has("at")) {
                    skipped++
                    return@mapNotNull null
                }
                UserData.LoggedOp(
                    id = id,
                    at = o.optLong("at"),
                    n = o.optLong("n"),
                    origin = o.optString("origin"),
                    subject = subject,
                    field = field,
                    item = o.optString("item"),
                    value = if (o.isNull("value")) null else o.optString("value"),
                )
            }
        return Decoded.Valid(ops, skipped)
    }
}
