// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.auth.google

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.library.connections.ConsentScreen
import `in`.onpy.lightview.engine.library.connections.GoogleOAuth
import `in`.onpy.lightview.engine.library.connections.SignInResult
import `in`.onpy.lightview.engine.source.drive.Token
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Before
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DriveAuthTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** What Google's token endpoint answers next: (status, body). */
    private var tokenAnswer = 200 to """{"access_token":"access","refresh_token":"refresh"}"""

    private val google =
        OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                val (status, body) = tokenAnswer
                Response
                    .Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message("")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build()

    private val auth =
        DriveAuth(
            context,
            DriveAuth.Secrets(
                client = Memory("1-abc.apps.googleusercontent.com\nsecret"),
                media = Memory(),
                appData = Memory(),
            ),
            io = Dispatchers.IO,
            oauth = { client -> GoogleOAuth(client, google) },
            accountEmail = { "user@example.com" },
        )

    @Before
    fun clearPrefs() {
        context
            .getSharedPreferences("drive_auth", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun aRevokedGrantSignsOut() =
        runBlocking {
            assertEquals(SignInResult.SignedIn("user@example.com"), auth.signIn(GoogleAnswers()))
            auth.invalidate("access")
            tokenAnswer = 400 to """{"error":"invalid_grant"}"""

            assertEquals(Token.SignInNeeded, auth.token())
            assertNull(auth.account.value)
        }

    @Test
    fun aBrokenClientKeepsTheGrant() =
        runBlocking {
            auth.signIn(GoogleAnswers())
            auth.invalidate("access")
            tokenAnswer = 401 to """{"error":"invalid_client"}"""

            assertEquals(Token.SignInNeeded, auth.token())
            assertNotNull(auth.account.value)
        }

    /** Plays the browser: Google sends it straight back to the app with a code. */
    private class GoogleAnswers : ConsentScreen {
        private val dismissed = CompletableDeferred<Unit>()

        override suspend fun show(url: String) {
            val consent = url.toHttpUrl()
            val back = "${consent.queryParameter("redirect_uri")}/?code=c&state=${consent.queryParameter("state")}"
            thread { OkHttpClient().newCall(Request.Builder().url(back).build()).execute().close() }
            dismissed.await()
        }

        override fun dismiss() {
            dismissed.complete(Unit)
        }
    }

    private class Memory(private var text: String? = null) : SecretStore {
        override fun save(text: String) {
            this.text = text
        }

        override fun load() = text

        override fun delete() {
            text = null
        }
    }
}
