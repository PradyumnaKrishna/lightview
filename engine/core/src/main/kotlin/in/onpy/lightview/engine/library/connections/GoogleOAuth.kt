// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.common.optText
import `in`.onpy.lightview.engine.common.parsedOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64

/** The user's own Desktop OAuth client, from their Google Cloud project. */
data class GoogleClient(val id: String, val secret: String) {
    companion object {
        /** Reads the JSON the Cloud Console downloads for a client. */
        fun parse(json: String): ClientFile {
            val root = parsedOrNull { JSONObject(json) } ?: return ClientFile.Unreadable
            // Only a Desktop client may redirect to the loopback address the app listens on.
            val installed =
                root.optJSONObject("installed")
                    ?: return if (root.has("web")) ClientFile.NotDesktop else ClientFile.Unreadable
            val id = installed.optText("client_id") ?: return ClientFile.Unreadable
            val secret = installed.optText("client_secret") ?: return ClientFile.Unreadable
            return ClientFile.Valid(GoogleClient(id, secret))
        }

        /** Null unless [id] has the shape of a Google client ID. */
        fun of(id: String, secret: String): GoogleClient? {
            val trimmed = id.trim()
            val key = secret.trim()
            if (!trimmed.endsWith(".apps.googleusercontent.com") || key.isEmpty()) return null
            return GoogleClient(trimmed, key)
        }
    }
}

sealed interface ClientFile {
    data class Valid(val client: GoogleClient) : ClientFile

    /** A Web or other client: Google refuses the loopback redirect for those. */
    data object NotDesktop : ClientFile

    data object Unreadable : ClientFile
}

/** What Google answered a token request. */
sealed interface TokenGrant {
    /** [refresh] is null on a refresh, which keeps the old one. */
    data class Granted(val access: String, val refresh: String?) : TokenGrant

    data class Refused(val refusal: Refusal) : TokenGrant

    data object Offline : TokenGrant
}

enum class Refusal {
    /** The client was deleted, disabled or mistyped: the user fixes it in their project. */
    Client,

    /** The grant was revoked or expired, as it does after 7 days in a project left in Testing. */
    Grant,

    Other,
}

/** A PKCE pair: [challenge] goes into the consent URL, [verifier] into the code exchange. */
class Pkce private constructor(val verifier: String) {
    val challenge: String =
        BASE64URL.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    companion object {
        fun create(random: SecureRandom = SecureRandom()): Pkce =
            Pkce(BASE64URL.encodeToString(ByteArray(48).also(random::nextBytes)))

        private val BASE64URL: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    }
}

/** Google's OAuth endpoints for an installed app, as RFC 8252 describes it. Blocking: call off the main thread. */
class GoogleOAuth(
    private val client: GoogleClient,
    private val http: OkHttpClient = SHARED,
    private val tokenEndpoint: String = TOKEN_ENDPOINT,
) {
    fun consentUrl(redirect: String, scope: String, pkce: Pkce, state: String, account: String?): String =
        AUTH_ENDPOINT
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("client_id", client.id)
            .addQueryParameter("redirect_uri", redirect)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("scope", scope)
            .addQueryParameter("access_type", "offline")
            // A refresh token is only issued again when consent is shown again. With no account named, Google asks
            // which one, so another account can be added while one is signed in.
            .addQueryParameter("prompt", if (account == null) "select_account consent" else "consent")
            .addQueryParameter("code_challenge", pkce.challenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("state", state)
            .apply { if (account != null) addQueryParameter("login_hint", account) }
            .build()
            .toString()

    fun exchange(code: String, pkce: Pkce, redirect: String): TokenGrant =
        post(
            "code" to code,
            "code_verifier" to pkce.verifier,
            "redirect_uri" to redirect,
            "grant_type" to "authorization_code",
        )

    fun refresh(refreshToken: String): TokenGrant =
        post(
            "refresh_token" to refreshToken,
            "grant_type" to "refresh_token",
        )

    private fun post(vararg fields: Pair<String, String>): TokenGrant {
        val form =
            FormBody
                .Builder()
                .add("client_id", client.id)
                .add("client_secret", client.secret)
                .apply { fields.forEach { (k, v) -> add(k, v) } }
                .build()
        val request =
            Request
                .Builder()
                .url(tokenEndpoint)
                .post(form)
                .build()
        return try {
            http.newCall(request).execute().use { response ->
                val body = parsedOrNull { JSONObject(response.body.string()) }
                val access = body?.optText("access_token")
                when {
                    response.isSuccessful && access != null -> TokenGrant.Granted(access, body.optText("refresh_token"))
                    else -> TokenGrant.Refused(refusal(body?.optText("error")))
                }
            }
        } catch (_: IOException) {
            TokenGrant.Offline
        }
    }

    private fun refusal(error: String?): Refusal =
        when (error) {
            "invalid_client", "unauthorized_client" -> Refusal.Client
            "invalid_grant" -> Refusal.Grant
            else -> Refusal.Other
        }

    companion object {
        const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val DRIVE_READONLY = "https://www.googleapis.com/auth/drive.readonly"
        const val DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"

        private val SHARED: OkHttpClient =
            OkHttpClient
                .Builder()
                .callTimeout(Duration.ofSeconds(30))
                .build()
    }
}
