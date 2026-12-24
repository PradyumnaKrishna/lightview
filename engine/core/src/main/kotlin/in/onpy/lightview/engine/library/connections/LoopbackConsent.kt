// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import kotlin.coroutines.resume

sealed interface Consent {
    data class Granted(val access: String, val refresh: String) : Consent

    /** The user closed or refused Google's consent screen. */
    data object Cancelled : Consent

    data class Refused(val refusal: Refusal) : Consent

    data object Offline : Consent
}

/** Google's consent screen, in the browser. */
interface ConsentScreen {
    /** Returns once the user is back in the app, whether or not they finished. */
    suspend fun show(url: String)

    /** Brings the app back once Google has answered. */
    fun dismiss()
}

/**
 * Asks for [scope] through Google's consent screen, with the code returned to a one-shot listener on
 * the loopback address. [page] is what the browser shows once Google sends it back.
 */
suspend fun GoogleOAuth.consent(
    scope: String,
    account: String?,
    page: String,
    screen: ConsentScreen,
    io: CoroutineDispatcher = Dispatchers.IO,
): Consent {
    // The address the redirect names: Android's own loopback address is IPv6's, which 127.0.0.1 doesn't reach.
    val server = withContext(io) { ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) }
    return server.use {
        val redirect = "http://127.0.0.1:${server.localPort}"
        val pkce = Pkce.create()
        val state =
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteArray(16).also(SecureRandom()::nextBytes),
            )
        val answer =
            coroutineScope {
                val answered = async { awaitRedirect(server, state, page).also { screen.dismiss() } }
                screen.show(consentUrl(redirect, scope, pkce, state, account))
                // Back in the app without an answer: one may still be on its way from the browser.
                withTimeoutOrNull(LATE_ANSWER_MS) { answered.await() } ?: run {
                    answered.cancel()
                    null
                }
            }
        when (answer) {
            null, Redirect.Denied -> {
                Consent.Cancelled
            }

            is Redirect.Code -> {
                when (val grant = withContext(io) { exchange(answer.code, pkce, redirect) }) {
                    is TokenGrant.Granted -> {
                        grant.refresh?.let { Consent.Granted(grant.access, it) }
                            ?: Consent.Refused(Refusal.Other)
                    }

                    is TokenGrant.Refused -> {
                        Consent.Refused(grant.refusal)
                    }

                    TokenGrant.Offline -> {
                        Consent.Offline
                    }
                }
            }
        }
    }
}

internal sealed interface Redirect {
    data class Code(val code: String) : Redirect

    data object Denied : Redirect

    companion object {
        /** Null for a request that isn't Google's redirect, such as the browser asking for a favicon. */
        fun of(requestLine: String, state: String): Redirect? {
            val target = requestLine.split(' ').getOrNull(1) ?: return null
            val url = "http://127.0.0.1$target".toHttpUrlOrNull() ?: return null
            if (url.queryParameter("state") != state) return null
            url.queryParameter("code")?.let { return Code(it) }
            return if (url.queryParameter("error") != null) Denied else null
        }
    }
}

private suspend fun awaitRedirect(server: ServerSocket, state: String, page: String): Redirect =
    suspendCancellableCoroutine { continuation ->
        // Closing the socket ends a blocked accept, so cancelling never leaves the port open.
        continuation.invokeOnCancellation { server.close() }
        Thread {
            while (continuation.isActive) {
                val socket =
                    try {
                        server.accept()
                    } catch (_: IOException) {
                        return@Thread
                    }
                // A stray request that breaks off is ignored; the listener waits for Google's.
                val answer =
                    try {
                        socket.use { reply(it, state, page) }
                    } catch (_: IOException) {
                        null
                    }
                if (answer != null) {
                    continuation.resume(answer)
                    return@Thread
                }
            }
        }.apply { isDaemon = true }.start()
    }

private fun reply(socket: Socket, state: String, page: String): Redirect? {
    socket.soTimeout = READ_TIMEOUT_MS
    // The headers too: closing on unread bytes resets the connection, and the browser shows an error.
    val request = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
    val line = request.readLine().orEmpty()
    while (!request.readLine().isNullOrEmpty()) Unit
    val redirect = Redirect.of(line, state)
    val body = (if (redirect == null) "" else page).toByteArray()
    val status = if (redirect == null) "404 Not Found" else "200 OK"
    try {
        socket.getOutputStream().apply {
            write(
                "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    .toByteArray(),
            )
            write(body)
            flush()
        }
    } catch (_: IOException) {
        // Android may freeze the app behind the browser until the user closes it: Google's answer still counts.
    }
    return redirect
}

private const val READ_TIMEOUT_MS = 10_000

private const val LATE_ANSWER_MS = 3_000L
