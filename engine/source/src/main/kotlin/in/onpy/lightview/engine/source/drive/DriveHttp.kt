// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.common.EngineInternal
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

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
    fun send(request: Request.Builder, stalled: SourceError? = null): Response =
        runBlocking { execute(request, stalled) }

    /**
     * Like [send], but cancellation cancels the in-flight call instead of leaving it to time out.
     * A dropped connection is [SourceError.Offline]; with [stalled], so is a read that received
     * nothing for the stall limit.
     */
    suspend fun execute(request: Request.Builder, stalled: SourceError? = null): Response {
        val built = authenticated(request)
        val call = http.newCall(built)
        return coroutineScope {
            val answered = AtomicBoolean(false)
            // A call blocked on the network ends at once when the caller is cancelled: the
            // watcher, cancelled with it, cancels the call; a successful answer keeps its body.
            val watcher =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!answered.get()) call.cancel()
                    }
                }
            try {
                val response =
                    offlineOnDrop {
                        try {
                            call.execute()
                        } catch (e: IOException) {
                            currentCoroutineContext().ensureActive()
                            if (e is SocketTimeoutException && stalled != null) {
                                throw SourceException(stalled, DriveSource.STALLED, e)
                            }
                            throw e
                        }
                    }
                answered.set(true)
                response
            } finally {
                watcher.cancel()
            }
        }
    }

    private fun authenticated(request: Request.Builder): Request {
        val bearer =
            when (val t = tokens.token()) {
                is Token.Granted -> t.value
                Token.SignInNeeded -> throw SourceException(SourceError.AuthExpired, "Sign in to Drive again")
                is Token.Unavailable -> throw SourceException(t.error, "No Drive token now")
            }
        return request.header("Authorization", "Bearer $bearer").build()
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
