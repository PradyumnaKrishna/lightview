// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.common.EngineInternal
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Drive's authenticated, paced client: a refused token is refreshed once, and [pacer] slows every request
 * Drive asks it to. It sends what its caller builds.
 */
@EngineInternal
class DriveHttp(
    private val tokens: TokenProvider,
    pacer: Interceptor = DrivePacer.DRIVE,
    client: OkHttpClient = DriveSource.SHARED,
) {
    private val http =
        client
            .newBuilder()
            .authenticator(DriveSource.TokenRefresh(tokens))
            .addInterceptor(pacer)
            .build()

    /**
     * Any answer is returned, and is the caller's to close. A dropped connection is [SourceError.Offline];
     * with [stalled], so is a read that received nothing for the stall limit.
     */
    fun send(request: Request.Builder, stalled: SourceError? = null): Response {
        val bearer =
            when (val t = tokens.token()) {
                is Token.Granted -> t.value
                Token.SignInNeeded -> throw SourceException(SourceError.AuthExpired, "Sign in to Drive again")
                is Token.Unavailable -> throw SourceException(t.error, "No Drive token now")
            }
        val built = request.header("Authorization", "Bearer $bearer").build()
        return offlineOnDrop {
            try {
                http.newCall(built).execute()
            } catch (e: SocketTimeoutException) {
                throw if (stalled == null) e else SourceException(stalled, DriveSource.STALLED, e)
            }
        }
    }

    /** The start of a failed answer, which names Drive's reason; empty when it can't be read. */
    fun reason(response: Response): String =
        try {
            response.peekBody(REASON_BYTES).string()
        } catch (_: IOException) {
            ""
        }

    /** Closes [response]. */
    fun failure(response: Response): SourceException =
        response.use { SourceException(DriveSource.classify(it.code, reason(it)), "Drive answered ${it.code}") }

    fun json(body: ByteArray): JSONObject =
        try {
            JSONObject(String(body))
        } catch (e: JSONException) {
            throw SourceException(SourceError.Unknown, "Drive's answer could not be read", e)
        }
}
