// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class GoogleOAuthTest {
    private val client = GoogleClient("1-abc.apps.googleusercontent.com", "secret")
    private var tokenStatus = 200
    private var tokenBody = """{"access_token":"access","refresh_token":"refresh"}"""
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/token") { exchange ->
                exchange.use {
                    val bytes = tokenBody.toByteArray()
                    it.sendResponseHeaders(tokenStatus, bytes.size.toLong())
                    it.responseBody.write(bytes)
                }
            }
            start()
        }
    private val oauth = GoogleOAuth(client, OkHttpClient(), "http://127.0.0.1:${server.address.port}/token")

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun `only a desktop client file is accepted`() {
        val desktop = """{"installed":{"client_id":"1-abc.apps.googleusercontent.com","client_secret":"s"}}"""
        assertEquals(
            ClientFile.Valid(GoogleClient("1-abc.apps.googleusercontent.com", "s")),
            GoogleClient.parse(desktop),
        )
        assertEquals(ClientFile.NotDesktop, GoogleClient.parse("""{"web":{"client_id":"x","client_secret":"s"}}"""))
    }

    @Test
    fun `a revoked or expired grant is told apart from a broken client`() {
        tokenStatus = 400
        tokenBody = """{"error":"invalid_grant"}"""
        assertEquals(TokenGrant.Refused(Refusal.Grant), oauth.refresh("refresh"))
        tokenStatus = 401
        tokenBody = """{"error":"invalid_client"}"""
        assertEquals(TokenGrant.Refused(Refusal.Client), oauth.refresh("refresh"))
    }

    @Test
    fun `the code returned to the loopback address is exchanged for a refresh token`() =
        runBlocking {
            val consent = oauth.consent(GoogleOAuth.DRIVE_READONLY, account = null, page = "done", Google("code=c1"))
            assertEquals(Consent.Granted("access", "refresh"), consent)
        }

    @Test
    fun `closing the consent screen cancels the sign-in`() =
        runBlocking {
            val consent =
                oauth.consent(
                    GoogleOAuth.DRIVE_READONLY,
                    account = null,
                    page = "done",
                    Google("error=access_denied"),
                )
            assertEquals(Consent.Cancelled, consent)
        }

    @Test
    fun `an answer counts though the user closed the browser before its page arrived`() =
        runBlocking {
            val closed =
                object : ConsentScreen {
                    override suspend fun show(url: String) {
                        val consent = url.toHttpUrl()
                        val back = consent.queryParameter("redirect_uri")!!.toHttpUrl()
                        Socket(back.host, back.port).use {
                            val request = "GET /?code=c1&state=${consent.queryParameter("state")} HTTP/1.1\r\n"
                            it.getOutputStream().write(request.toByteArray())
                        }
                    }

                    override fun dismiss() = Unit
                }
            // Long enough that the reply can't all leave before the closed connection is noticed.
            val page = "done".repeat(1_000_000)
            assertEquals(
                Consent.Granted("access", "refresh"),
                oauth.consent(GoogleOAuth.DRIVE_READONLY, account = null, page, closed),
            )
        }

    /** Plays the browser and Google: sends the user back to the app's redirect address with [answer]. */
    private class Google(private val answer: String) : ConsentScreen {
        private val dismissed = CompletableDeferred<Unit>()

        override suspend fun show(url: String) {
            val consent = url.toHttpUrl()
            val back = "${consent.queryParameter("redirect_uri")}/?$answer&state=${consent.queryParameter("state")}"
            thread { OkHttpClient().newCall(Request.Builder().url(back).build()).execute().close() }
            dismissed.await()
        }

        override fun dismiss() {
            dismissed.complete(Unit)
        }
    }
}
