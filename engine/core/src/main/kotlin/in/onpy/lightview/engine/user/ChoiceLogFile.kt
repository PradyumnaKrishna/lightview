// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.backup.BackupRefusal
import `in`.onpy.lightview.engine.io.DocumentVersion
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * A backup's `choices.json`. Restoring merges logs, so restoring twice adds nothing and the newest change wins.
 *
 * ```
 * {"format": "lightview-choices", "version": 6, "readVersion": 6,
 *  "ops": [{"id": "…", "at": 1761559200000, "n": 0, "origin": "…", "subject": "<fingerprint or album ID>",
 *           "field": "favorite", "item": "", "value": "1"}]}
 * ```
 */
object ChoiceLogFile {
    const val FORMAT = "lightview-choices"

    const val VERSION = 6
    const val READ_VERSION = 6

    /** Backups made by the app's earlier versions are still restored. */
    const val OLDEST_FILE = 4

    fun encode(ops: List<UserData.LoggedOp>): String =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("readVersion", READ_VERSION)
            .put("ops", opsToJson(ops))
            .toString()

    fun opsToJson(ops: List<UserData.LoggedOp>): JSONArray =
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
        )

    /** The count is of malformed operations left out. */
    fun opsFromJson(array: JSONArray): Pair<List<UserData.LoggedOp>, Int> {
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
        return ops to skipped
    }

    sealed interface Decoded {
        data class Valid(val ops: List<UserData.LoggedOp>, val skipped: Int) : Decoded

        data class Invalid(val refusal: BackupRefusal) : Decoded
    }

    /** Checks only the envelope: merging validates each operation, whatever its file's version. */
    fun decode(text: String, oldest: Int = VERSION): Decoded {
        val root =
            try {
                JSONObject(text)
            } catch (_: JSONException) {
                return Decoded.Invalid(BackupRefusal.Damaged)
            }
        if (root.optString("format") != FORMAT) return Decoded.Invalid(BackupRefusal.Damaged)
        when (DocumentVersion.of(root, VERSION, oldest)) {
            DocumentVersion.Readable -> Unit
            DocumentVersion.Newer -> return Decoded.Invalid(BackupRefusal.MadeByNewer)
            DocumentVersion.Older -> return Decoded.Invalid(BackupRefusal.MadeEarlier)
        }
        val array = root.optJSONArray("ops") ?: return Decoded.Invalid(BackupRefusal.Damaged)
        val (ops, skipped) = opsFromJson(array)
        return Decoded.Valid(ops, skipped)
    }
}
