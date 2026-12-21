// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.format.DateTimeParseException

// Android ships org.json at runtime, and its optString gives "" for a missing key.

fun JSONObject.optText(key: String): String? = optString(key).ifEmpty { null }

fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

inline fun <T> parsedOrNull(parse: () -> T): T? =
    try {
        parse()
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: DateTimeParseException) {
        null
    }
