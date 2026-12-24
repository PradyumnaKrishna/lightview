// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.auth.google

import android.content.Context
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.platform.KeystoreSecretStore
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.library.connections.Auth
import `in`.onpy.lightview.engine.library.connections.Consent
import `in`.onpy.lightview.engine.library.connections.ConsentScreen
import `in`.onpy.lightview.engine.library.connections.DriveAccount
import `in`.onpy.lightview.engine.library.connections.GoogleClient
import `in`.onpy.lightview.engine.library.connections.GoogleOAuth
import `in`.onpy.lightview.engine.library.connections.Refusal
import `in`.onpy.lightview.engine.library.connections.SignInResult
import `in`.onpy.lightview.engine.library.connections.TokenGrant
import `in`.onpy.lightview.engine.library.connections.consent
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.drive.DriveSource
import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** Signing in needs Google's consent screen and the user's own Google client, which the core's [Auth] leaves out. */
interface DriveAccess : Auth {
    /** Null until the user sets one in Settings. */
    fun client(): GoogleClient?

    /** Null forgets it, and signs out: tokens are only good with the client that issued them. */
    suspend fun setClient(client: GoogleClient?)

    suspend fun signIn(screen: ConsentScreen): SignInResult

    /** Without [screen], only says whether the grant is already there; a grant still to ask for reads as cancelled. */
    suspend fun allowAppData(screen: ConsentScreen?): SignInResult
}

internal object SignedOut : DriveAccess {
    override val account: StateFlow<DriveAccount?> = MutableStateFlow(null)
    override val lastAccount: String? = null

    override fun token() = Token.SignInNeeded

    override fun invalidate(token: String) = Unit

    override fun client(): GoogleClient? = null

    override suspend fun setClient(client: GoogleClient?) = Unit

    override suspend fun signIn(screen: ConsentScreen) = SignInResult.NoClient

    override suspend fun signOut() = Unit

    override val appData: TokenProvider = this

    override suspend fun allowAppData(screen: ConsentScreen?) = SignInResult.Failed(SourceError.AuthExpired)
}

internal object FakeDriveAccess : DriveAccess {
    override val account: StateFlow<DriveAccount?> = MutableStateFlow(DriveAccount("user@example.com"))
    override val lastAccount: String = "user@example.com"

    override fun token() = Token.Granted("token")

    override fun invalidate(token: String) = Unit

    override fun client(): GoogleClient = GoogleClient("fake.apps.googleusercontent.com", "fake")

    override suspend fun setClient(client: GoogleClient?) = Unit

    override suspend fun signIn(screen: ConsentScreen) = SignInResult.SignedIn("user@example.com")

    override suspend fun signOut() = Unit

    override val appData: TokenProvider = this

    override suspend fun allowAppData(screen: ConsentScreen?) = SignInResult.SignedIn("user@example.com")
}

/**
 * Signs in through the user's own Desktop client, with refresh tokens sealed in no-backup storage so
 * background work can use them. The media grant and sync's app-data grant are asked for and kept apart.
 */
class DriveAuth internal constructor(
    context: Context,
    secrets: Secrets,
    private val io: CoroutineDispatcher,
    private val clock: Clock = Clock.systemUTC(),
    private val oauth: (GoogleClient) -> GoogleOAuth = ::GoogleOAuth,
    private val accountEmail: (String) -> String? = { token -> DriveSource("root", fixed(token)).accountEmail() },
) : DriveAccess {
    /** The client, then the two refresh tokens. */
    internal data class Secrets(val client: SecretStore, val media: SecretStore, val appData: SecretStore)

    // The file names never change: secrets kept under them must stay readable.
    constructor(context: Context) : this(
        context,
        Secrets(
            client = KeystoreSecretStore(File(context.noBackupFilesDir, "google.client.enc")),
            media = KeystoreSecretStore(File(context.noBackupFilesDir, "google.media.enc")),
            appData = KeystoreSecretStore(File(context.noBackupFilesDir, "google.appdata.enc")),
        ),
        io = Dispatchers.IO,
    )

    private val clientStore = secrets.client
    private val mediaStore = secrets.media
    private val appDataStore = secrets.appData

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // What the browser shows once Google sends it back to the app.
    private val returnPage =
        "<!doctype html><meta name=viewport content=\"width=device-width\">" +
            "<p style=\"font:18px sans-serif;margin:48px 24px\">${context.getString(R.string.lv_sign_in_return)}</p>"

    private val signedIn =
        MutableStateFlow(
            // Signed in before with Play services: no refresh token of ours yet, so signed out.
            prefs
                .getString(
                    ACCOUNT,
                    null,
                )?.takeIf { mediaStore.load() != null }
                ?.let { DriveAccount(it.ifEmpty { null }) },
        )
    override val account: StateFlow<DriveAccount?> = signedIn.asStateFlow()
    override val lastAccount: String? get() = prefs.getString(LAST_ACCOUNT, null)

    private class CachedToken(val token: String, val at: Instant)

    private inner class ScopedTokens(private val store: SecretStore, private val withdrawn: () -> Unit) :
        TokenProvider {
        @Volatile var cached: CachedToken? = null

        /** Blocks on the network; never call on the main thread. */
        @Synchronized
        override fun token(): Token {
            if (signedIn.value == null) return Token.SignInNeeded
            cached?.let { if (Duration.between(it.at, clock.instant()) < TOKEN_LIFE) return Token.Granted(it.token) }
            val refresh = store.load() ?: return Token.SignInNeeded
            val client = client() ?: return Token.SignInNeeded
            return when (val grant = oauth(client).refresh(refresh)) {
                is TokenGrant.Granted -> {
                    cached = CachedToken(grant.access, clock.instant())
                    Token.Granted(grant.access)
                }

                is TokenGrant.Refused -> {
                    EngineLog.warn("drive auth: refresh refused (${grant.refusal})")
                    // A broken client is fixed in Settings; the grant itself may still be good.
                    if (grant.refusal == Refusal.Grant) {
                        store.delete()
                        withdrawn()
                    }
                    Token.SignInNeeded
                }

                TokenGrant.Offline -> {
                    Token.Unavailable(SourceError.Offline)
                }
            }
        }

        override fun invalidate(token: String) {
            if (cached?.token == token) cached = null
        }
    }

    // A revoked media grant signs out until the user grants it again.
    private val media = ScopedTokens(mediaStore) { forget() }

    private val appDataTokens = ScopedTokens(appDataStore) {}

    override fun token(): Token = media.token()

    override fun invalidate(token: String) = media.invalidate(token)

    override val appData: TokenProvider = appDataTokens

    override fun client(): GoogleClient? =
        clientStore
            .load()
            ?.lines()
            ?.takeIf { it.size == 2 }
            ?.let { (id, secret) -> GoogleClient(id, secret) }

    override suspend fun setClient(client: GoogleClient?) {
        if (client == client()) return
        withContext(io) {
            if (client == null) clientStore.delete() else clientStore.save("${client.id}\n${client.secret}")
            mediaStore.delete()
            appDataStore.delete()
        }
        forget()
    }

    override suspend fun signIn(screen: ConsentScreen): SignInResult {
        val client = client() ?: return SignInResult.NoClient
        val granted =
            when (
                val consent =
                    oauth(
                        client,
                    ).consent(GoogleOAuth.DRIVE_READONLY, lastAccount, returnPage, screen, io)
            ) {
                is Consent.Granted -> consent
                else -> return consent.toResult()
            }
        val email = withContext(io) { accountEmail(granted.access) }?.ifEmpty { null }
        withContext(io) {
            mediaStore.save(granted.refresh)
            // Sync's grant belongs to the account it was given for.
            if (prefs.getString(ACCOUNT, null) != email.orEmpty()) appDataStore.delete()
        }
        appDataTokens.cached = null
        media.cached = CachedToken(granted.access, clock.instant())
        prefs.edit().putString(ACCOUNT, email.orEmpty()).apply()
        signedIn.value = DriveAccount(email)
        return SignInResult.SignedIn(email)
    }

    override suspend fun allowAppData(screen: ConsentScreen?): SignInResult {
        val email = (signedIn.value ?: return SignInResult.Failed(SourceError.AuthExpired)).email
        if (withContext(io) { appDataStore.load() } != null) return SignInResult.SignedIn(email)
        screen ?: return SignInResult.Cancelled
        val client = client() ?: return SignInResult.NoClient
        return when (val consent = oauth(client).consent(GoogleOAuth.DRIVE_APPDATA, email, returnPage, screen, io)) {
            is Consent.Granted -> {
                withContext(io) { appDataStore.save(consent.refresh) }
                appDataTokens.cached = CachedToken(consent.access, clock.instant())
                SignInResult.SignedIn(email)
            }

            else -> {
                consent.toResult()
            }
        }
    }

    override fun rememberAccount(email: String) {
        prefs.edit().putString(LAST_ACCOUNT, email).apply()
    }

    override suspend fun signOut() {
        withContext(io) {
            mediaStore.delete()
            appDataStore.delete()
        }
        forget()
    }

    private fun forget() {
        media.cached = null
        appDataTokens.cached = null
        prefs.edit().remove(ACCOUNT).apply()
        signedIn.value = null
    }

    private fun Consent.toResult(): SignInResult =
        when (this) {
            is Consent.Granted -> {
                SignInResult.Failed(SourceError.Unknown)
            }

            Consent.Cancelled -> {
                SignInResult.Cancelled
            }

            Consent.Offline -> {
                SignInResult.Failed(SourceError.Offline)
            }

            is Consent.Refused -> {
                if (refusal ==
                    Refusal.Client
                ) {
                    SignInResult.ClientRefused
                } else {
                    SignInResult.Failed(SourceError.Unknown)
                }
            }
        }

    private companion object {
        const val PREFS = "drive_auth"
        const val ACCOUNT = "account"
        const val LAST_ACCOUNT = "last_account"

        /** Short of the hour Google's tokens last, so one is never used as it expires. */
        val TOKEN_LIFE: Duration = Duration.ofMinutes(45)
    }
}

private fun fixed(token: String) =
    object : TokenProvider {
        override fun token() = Token.Granted(token)

        override fun invalidate(token: String) = Unit
    }
