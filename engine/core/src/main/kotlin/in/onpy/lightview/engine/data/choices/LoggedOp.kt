// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import `in`.onpy.lightview.engine.user.db.Choice_held
import `in`.onpy.lightview.engine.user.db.Choice_op
import org.json.JSONArray
import org.json.JSONObject

/** The choice-log operation, as backups, copies and batches carry it. Its fields and their JSON are frozen. */
data class LoggedOp(
    val id: String,
    val at: Long,
    val n: Long,
    val origin: String,
    val subject: String,
    val field: String,
    val item: String,
    val value: String?,
) {
    companion object {
        fun opsToJson(ops: List<LoggedOp>): JSONArray =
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
        fun opsFromJson(array: JSONArray): Pair<List<LoggedOp>, Int> {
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
                    LoggedOp(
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
    }
}

internal fun Choice_op.toLogged() = LoggedOp(id, at, n, origin, subject, field_, item, value_)

internal fun Choice_held.toLogged() = LoggedOp(id, at, n, origin, subject, field_, item, value_)
