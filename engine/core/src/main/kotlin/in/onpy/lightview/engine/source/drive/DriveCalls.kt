// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

internal fun TokenProvider.bearer(): String =
    when (val t = token()) {
        is Token.Granted -> t.value
        Token.SignInNeeded -> throw SourceException(SourceError.AuthExpired, "Sign in to Drive again")
        is Token.Unavailable -> throw SourceException(t.error, "No Drive token now")
    }

/** Closes [response]. */
internal fun driveFailure(response: Response): SourceException {
    val reason =
        response.use {
            try {
                it.peekBody(REASON_BYTES).string()
            } catch (_: IOException) {
                ""
            }
        }
    return SourceException(DriveSource.classify(response.code, reason), "Drive answered ${response.code}")
}

internal fun driveJson(body: ByteArray): JSONObject =
    try {
        JSONObject(String(body))
    } catch (e: JSONException) {
        throw SourceException(SourceError.Unknown, "Drive's answer could not be read", e)
    }

internal inline fun <T> offlineOnDrop(message: String = "No connection", block: () -> T): T =
    try {
        block()
    } catch (e: IOException) {
        throw SourceException(SourceError.Offline, e.message ?: message, e)
    }

internal const val REASON_BYTES = 4096L
