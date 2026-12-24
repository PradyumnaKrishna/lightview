// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.auth.google

import android.content.Context
import `in`.onpy.lightview.engine.android.R
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.platform.KeystoreSecretStore
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.common.strings
import `in`.onpy.lightview.engine.library.connections.Auth
import `in`.onpy.lightview.engine.library.connections.Consent
import `in`.onpy.lightview.engine.library.connections.ConsentScreen
import `in`.onpy.lightview.engine.library.connections.GoogleClient
import `in`.onpy.lightview.engine.library.connections.GoogleOAuth
import `in`.onpy.lightview.engine.library.connections.Refusal
import `in`.onpy.lightview.engine.library.connections.SignInResult
import `in`.onpy.lightview.engine.library.connections.SignedOutTokens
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** Signing in needs Google's consent screen and the user's own Google client, which the core's [Auth] leaves out. */
interface DriveAccess : Auth {
    /** Null until the user sets one in Settings. */
    fun client(): GoogleClient?

    /** Null forgets it, and signs every account out: tokens are only good with the client that issued them. */
    suspend fun setClient(client: GoogleClient?)

    /** Adds the account the user picks on Google's screen, or [account]; one already signed in is granted again. */
    suspend fun signIn(screen: ConsentScreen, account: String? = null): SignInResult

    /**
     * For the account sync keeps its files with, signed out or not: another's hidden folder holds other files. Only
     * [starting] sync chooses it anew, as the first signed in. Without [screen], only says whether the grant is
     * already there; a grant still to ask for reads as cancelled.
     */
    suspend fun allowAppData(screen: ConsentScreen?, starting: Boolean): SignInResult
}

internal object SignedOut : DriveAccess {
    override val accounts: StateFlow<List<String>> = MutableStateFlow(emptyList())

    override fun tokens(account: String): TokenProvider = SignedOutTokens

    override fun client(): GoogleClient? = null

    override suspend fun setClient(client: GoogleClient?) = Unit

    override suspend fun signIn(screen: ConsentScreen, account: String?) = SignInResult.NoClient

    override suspend fun signOut(account: String) = Unit

    override val appData: TokenProvider = SignedOutTokens

    override val formerAccount: String? = null

    override suspend fun allowAppData(screen: ConsentScreen?, starting: Boolean) =
        SignInResult.Failed(SourceError.AuthExpired)
}

/** Debug builds against the fake Drive: each sign-in adds the next of a few made-up accounts. */
internal class FakeDriveAccess : DriveAccess {
    private val signedIn = MutableStateFlow(listOf(FAKE_ACCOUNTS.first()))

    override val accounts: StateFlow<List<String>> = signedIn.asStateFlow()

    override fun tokens(account: String): TokenProvider =
        if (account in
            signedIn.value
        ) {
            fixed("token")
        } else {
            SignedOutTokens
        }

    override fun client(): GoogleClient = GoogleClient("fake.apps.googleusercontent.com", "fake")

    override suspend fun setClient(client: GoogleClient?) = Unit

    override suspend fun signIn(screen: ConsentScreen, account: String?): SignInResult {
        val next = account ?: FAKE_ACCOUNTS.firstOrNull { it !in signedIn.value } ?: FAKE_ACCOUNTS.last()
        signedIn.update { (it + next).distinct() }
        return SignInResult.SignedIn(next)
    }

    override suspend fun signOut(account: String) {
        signedIn.update { it - account }
    }

    override val appData: TokenProvider = fixed("token")

    override val formerAccount: String? = null

    override suspend fun allowAppData(screen: ConsentScreen?, starting: Boolean) =
        SignInResult.SignedIn(FAKE_ACCOUNTS.first())

    private companion object {
        val FAKE_ACCOUNTS = listOf("user@example.com", "family@example.com", "work@example.com")
    }
}

/**
 * Signs in through the user's own Desktop client, with each account's refresh tokens sealed in no-backup storage
 * so background work can use them. The media grant and sync's app-data grant are asked for and kept apart.
 */
class DriveAuth internal constructor(
    context: Context,
    private val stores: Stores,
    private val io: CoroutineDispatcher,
    private val clock: Clock = Clock.systemUTC(),
    private val oauth: (GoogleClient) -> GoogleOAuth = ::GoogleOAuth,
    private val accountEmail: (String) -> String? = { token -> DriveSource("root", fixed(token)).accountEmail() },
) : DriveAccess {
    /** The client, and each account's two refresh tokens by the file name's middle part. */
    internal class Stores(val client: SecretStore, val token: (name: String) -> SecretStore)

    // The file names never change: secrets kept under them must stay readable.
    constructor(context: Context) : this(
        context,
        Stores(
            client = KeystoreSecretStore(File(context.noBackupFilesDir, "google.client.enc")),
            token = { name -> KeystoreSecretStore(File(context.noBackupFilesDir, "google.$name.enc")) },
        ),
        io = Dispatchers.IO,
    )

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // What the browser shows once Google sends it back to the app.
    private val returnPage =
        "<!doctype html><meta name=viewport content=\"width=device-width\">" +
            "<p style=\"font:18px sans-serif;margin:48px 24px\">${context.getString(R.string.lv_sign_in_return)}</p>"

    // Before [signedIn], which reads it.
    private val granted = ConcurrentHashMap<String, Granted>()

    private val signedIn =
        MutableStateFlow(
            prefs
                .getString(ACCOUNTS, null)
                ?.let { JSONArray(it).strings() }
                .orEmpty()
                .filter { granted(it).media.store.load() != null },
        )
    override val accounts: StateFlow<List<String>> = signedIn.asStateFlow()

    override val formerAccount: String? get() = prefs.getString(FORMER, null)

    private class CachedToken(val token: String, val at: Instant)

    private inner class ScopedTokens(val store: SecretStore, private val withdrawn: () -> Unit) : TokenProvider {
        @Volatile var cached: CachedToken? = null

        /** Blocks on the network; never call on the main thread. */
        @Synchronized
        override fun token(): Token {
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
                    when (grant.refusal) {
                        Refusal.Grant -> {
                            // A sign-in meanwhile left a new one.
                            if (store.load() == refresh) {
                                store.delete()
                                cached = null
                                withdrawn()
                            }
                            Token.SignInNeeded
                        }

                        // Fixed in Settings; the grant itself may still be good.
                        Refusal.Client -> {
                            Token.SignInNeeded
                        }

                        Refusal.Other -> {
                            Token.Unavailable(SourceError.Unavailable)
                        }
                    }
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

    private inner class Granted(account: String) {
        // A revoked media grant signs the account out until the user grants it again.
        val media = ScopedTokens(stores.token("${nameOf(account)}.media")) { forget(account) }
        val appData = ScopedTokens(stores.token("${nameOf(account)}.appdata")) {}
    }

    private fun granted(account: String): Granted = granted.getOrPut(account) { Granted(account) }

    override fun tokens(account: String): TokenProvider =
        if (account in signedIn.value) granted(account).media else SignedOutTokens

    private val syncTokens: TokenProvider
        get() = prefs.getString(SYNC, null)?.let { granted(it).appData } ?: SignedOutTokens

    override val appData: TokenProvider =
        object : TokenProvider {
            override fun token(): Token = syncTokens.token()

            override fun invalidate(token: String) = syncTokens.invalidate(token)
        }

    override fun client(): GoogleClient? =
        stores.client
            .load()
            ?.lines()
            ?.takeIf { it.size == 2 }
            ?.let { (id, secret) -> GoogleClient(id, secret) }

    override suspend fun setClient(client: GoogleClient?) {
        if (client == client()) return
        withContext(io) {
            if (client == null) stores.client.delete() else stores.client.save("${client.id}\n${client.secret}")
        }
        // Sync's grant outlasts a media grant Google withdrew.
        (signedIn.value + listOfNotNull(prefs.getString(SYNC, null))).distinct().forEach { signOut(it) }
    }

    override suspend fun signIn(screen: ConsentScreen, account: String?): SignInResult {
        val client = client() ?: return SignInResult.NoClient
        val granted =
            when (val consent = oauth(client).consent(GoogleOAuth.DRIVE_READONLY, account, returnPage, screen, io)) {
                is Consent.Granted -> consent
                else -> return consent.toResult()
            }
        val email =
            withContext(io) { accountEmail(granted.access) }?.ifEmpty { null }
                ?: return SignInResult.Failed(SourceError.Unknown)
        val tokens = granted(email)
        withContext(io) { tokens.media.store.save(granted.refresh) }
        tokens.media.cached = CachedToken(granted.access, clock.instant())
        signedIn.update { (it + email).distinct() }
        save()
        return SignInResult.SignedIn(email)
    }

    override suspend fun allowAppData(screen: ConsentScreen?, starting: Boolean): SignInResult {
        val home = prefs.getString(SYNC, null)
        val email =
            home?.takeIf { it in signedIn.value }
                ?: signedIn.value.firstOrNull().takeIf { starting || home == null }
                ?: return SignInResult.Failed(SourceError.AuthExpired)
        val tokens = granted(email).appData
        if (withContext(io) { tokens.store.load() } != null) return syncWith(email)
        screen ?: return SignInResult.Cancelled
        val client = client() ?: return SignInResult.NoClient
        return when (val consent = oauth(client).consent(GoogleOAuth.DRIVE_APPDATA, email, returnPage, screen, io)) {
            is Consent.Granted -> {
                // Google's page lets the user switch accounts.
                val granted = withContext(io) { accountEmail(consent.access) }
                if (granted != email) {
                    return SignInResult.Failed(if (granted == null) SourceError.Unknown else SourceError.AuthExpired)
                }
                withContext(io) { tokens.store.save(consent.refresh) }
                tokens.cached = CachedToken(consent.access, clock.instant())
                syncWith(email)
            }

            else -> {
                consent.toResult()
            }
        }
    }

    private fun syncWith(email: String): SignInResult {
        prefs.edit().putString(SYNC, email).apply()
        return SignInResult.SignedIn(email)
    }

    override suspend fun signOut(account: String) {
        val tokens = granted(account)
        withContext(io) {
            tokens.media.store.delete()
            tokens.appData.store.delete()
        }
        forget(account)
    }

    private fun forget(account: String) {
        granted.remove(account)?.let {
            it.media.cached = null
            it.appData.cached = null
        }
        signedIn.update { it - account }
        save()
    }

    private fun save() = prefs.edit().putString(ACCOUNTS, JSONArray(signedIn.value).toString()).apply()

    private companion object {
        const val PREFS = "drive_auth"
        const val ACCOUNTS = "accounts"
        const val SYNC = "sync_account"

        /** Written by releases that kept one account. */
        const val FORMER = "last_account"

        /** Short of the hour Google's tokens last, so one is never used as it expires. */
        val TOKEN_LIFE: Duration = Duration.ofMinutes(45)

        /** Emails hold characters file names can't. */
        fun nameOf(account: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(account.lowercase().toByteArray())
                .take(12)
                .joinToString("") { "%02x".format(it) }
    }
}

private fun fixed(token: String) =
    object : TokenProvider {
        override fun token() = Token.Granted(token)

        override fun invalidate(token: String) = Unit
    }

private fun Consent.toResult(): SignInResult =
    when (this) {
        is Consent.Granted -> SignInResult.Failed(SourceError.Unknown)
        Consent.Cancelled -> SignInResult.Cancelled
        Consent.Offline -> SignInResult.Failed(SourceError.Offline)
        is Consent.Refused -> refusal.toResult()
    }

private fun Refusal.toResult(): SignInResult =
    if (this == Refusal.Client) SignInResult.ClientRefused else SignInResult.Failed(SourceError.Unknown)

/** What the user calls each account on this phone, in place of its email. */
class AccountLabels(context: Context) {
    private val prefs = context.getSharedPreferences("account_labels", Context.MODE_PRIVATE)

    fun of(account: String): String? = prefs.getString(account, null)

    /** Blank goes back to the email. */
    fun set(account: String, label: String) {
        prefs.edit().apply { if (label.isBlank()) remove(account) else putString(account, label.trim()) }.apply()
    }
}
