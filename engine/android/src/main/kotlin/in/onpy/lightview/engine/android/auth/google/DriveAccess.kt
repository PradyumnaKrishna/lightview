// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.auth.google

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.library.connections.Auth
import `in`.onpy.lightview.engine.library.connections.DriveAccount
import `in`.onpy.lightview.engine.library.connections.SignInResult
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.drive.DriveSource
import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Signing in needs Android's consent screens, which the core's [Auth] leaves out. */
interface DriveAccess : Auth {
    /** [consent] gives back the consent screen's result, or null when the user closed it. */
    suspend fun signIn(consent: suspend (IntentSender) -> Intent?): SignInResult

    suspend fun allowAppData(consent: suspend (IntentSender) -> Intent?): SignInResult
}

internal object SignedOut : DriveAccess {
    override val account: StateFlow<DriveAccount?> = MutableStateFlow(null)
    override val lastAccount: String? = null

    override fun token() = Token.SignInNeeded

    override fun invalidate(token: String) = Unit

    override suspend fun signIn(consent: suspend (IntentSender) -> Intent?) =
        SignInResult.Failed(SourceError.AuthExpired)

    override suspend fun signOut() = Unit

    override val appData: TokenProvider = this

    override suspend fun allowAppData(consent: suspend (IntentSender) -> Intent?) =
        SignInResult.Failed(SourceError.AuthExpired)
}

internal object FakeDriveAccess : DriveAccess {
    override val account: StateFlow<DriveAccount?> = MutableStateFlow(DriveAccount("user@example.com"))
    override val lastAccount: String = "user@example.com"

    override fun token() = Token.Granted("token")

    override fun invalidate(token: String) = Unit

    override suspend fun signIn(consent: suspend (IntentSender) -> Intent?) = SignInResult.SignedIn("user@example.com")

    override suspend fun signOut() = Unit

    override val appData: TokenProvider = this

    override suspend fun allowAppData(consent: suspend (IntentSender) -> Intent?) =
        SignInResult.SignedIn("user@example.com")
}

// Only the account's email is kept; tokens live in memory and Play services.
class DriveAuth internal constructor(
    context: Context,
    private val client: AuthorizationClient = Identity.getAuthorizationClient(context),
    private val clock: Clock = Clock.systemUTC(),
    private val accountEmail: (String) -> String? = { token -> DriveSource("root", fixed(token)).accountEmail() },
) : DriveAccess {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Stored as "" when Drive gave no email.
    private val signedIn = MutableStateFlow(prefs.getString(ACCOUNT, null)?.let { DriveAccount(it.ifEmpty { null }) })
    override val account: StateFlow<DriveAccount?> = signedIn.asStateFlow()
    override val lastAccount: String? get() = prefs.getString(LAST_ACCOUNT, null)

    private data class CachedToken(val email: String?, val token: String, val at: Instant)

    private inner class ScopedTokens(private val scope: Scope, private val withdrawn: () -> Unit) : TokenProvider {
        @Volatile var cached: CachedToken? = null

        /** Blocks on Play services; never call on the main thread. */
        override fun token(): Token {
            val email = (signedIn.value ?: return Token.SignInNeeded).email
            cached?.let { entry ->
                if (entry.email == email && Duration.between(entry.at, clock.instant()) < TOKEN_LIFE) {
                    return Token.Granted(entry.token)
                }
            }
            return when (val authorized = authorize(email, scope)) {
                is Authorized.Granted -> {
                    Token.Granted(authorized.token).also {
                        cached = CachedToken(email, authorized.token, clock.instant())
                    }
                }

                is Authorized.NeedsConsent -> {
                    Token.SignInNeeded.also { withdrawn() }
                }

                is Authorized.Failed -> {
                    Token.Unavailable(authorized.error)
                }
            }
        }

        override fun invalidate(token: String) {
            if (cached?.token == token) cached = null
            // Play services caches it too; a refused token cleared there is fetched afresh.
            // Not clearing it (Play services stuck or failing) costs one more refusal.
            try {
                Tasks.await(
                    client.clearToken(ClearTokenRequest.builder().setToken(token).build()),
                    WAIT,
                    TimeUnit.SECONDS,
                )
            } catch (_: ExecutionException) {
            } catch (_: TimeoutException) {
            }
        }
    }

    // Consent withdrawn for the media: signed out until the user grants it again.
    private val media = ScopedTokens(DRIVE_READONLY) { forget() }

    private val appDataTokens = ScopedTokens(DRIVE_APPDATA) {}

    override fun token(): Token = media.token()

    override fun invalidate(token: String) = media.invalidate(token)

    override val appData: TokenProvider = appDataTokens

    override suspend fun allowAppData(consent: suspend (IntentSender) -> Intent?): SignInResult {
        val email = (signedIn.value ?: return SignInResult.Failed(SourceError.AuthExpired)).email
        return when (val outcome = resolveToken(email, DRIVE_APPDATA, consent)) {
            is TokenOutcome.Granted -> SignInResult.SignedIn(email)
            TokenOutcome.Cancelled -> SignInResult.Cancelled
            is TokenOutcome.Failed -> SignInResult.Failed(outcome.error)
        }
    }

    override suspend fun signIn(consent: suspend (IntentSender) -> Intent?): SignInResult {
        val token =
            when (val outcome = resolveToken(email = null, DRIVE_READONLY, consent)) {
                is TokenOutcome.Granted -> outcome.token
                TokenOutcome.Cancelled -> return SignInResult.Cancelled
                is TokenOutcome.Failed -> return SignInResult.Failed(outcome.error)
            }
        val email = withContext(Dispatchers.IO) { accountEmail(token) }?.ifEmpty { null }
        appDataTokens.cached = null
        media.cached = CachedToken(email, token, clock.instant())
        prefs.edit().putString(ACCOUNT, email.orEmpty()).apply()
        signedIn.value = DriveAccount(email)
        return SignInResult.SignedIn(email)
    }

    /**
     * Resolves an interactive authorization, following a second resolution when Play Services separates
     * account selection from the OAuth consent screen.
     */
    private suspend fun resolveToken(
        email: String?,
        scope: Scope,
        consent: suspend (IntentSender) -> Intent?,
    ): TokenOutcome {
        var step = withContext(Dispatchers.IO) { authorize(email, scope) }
        repeat(MAX_RESOLUTIONS) {
            when (val authorized = step) {
                is Authorized.Granted -> {
                    return TokenOutcome.Granted(authorized.token)
                }

                is Authorized.Failed -> {
                    return TokenOutcome.Failed(authorized.error)
                }

                is Authorized.NeedsConsent -> {
                    val answer = consent(authorized.intent) ?: return TokenOutcome.Cancelled
                    val result =
                        try {
                            client.getAuthorizationResultFromIntent(answer)
                        } catch (e: ApiException) {
                            return if (e.statusCode == CommonStatusCodes.CANCELED) {
                                TokenOutcome.Cancelled
                            } else {
                                EngineLog.warn("drive auth: consent failed (status=${e.statusCode})")
                                TokenOutcome.Failed(e.toSourceError())
                            }
                        }
                    result.accessToken?.let { return TokenOutcome.Granted(it) }
                    val nextIntent = result.pendingIntent?.intentSender
                    val picked = result.toGoogleSignInAccount()?.email?.ifEmpty { null }
                    step =
                        when {
                            result.hasResolution() && nextIntent != null -> {
                                Authorized.NeedsConsent(nextIntent)
                            }

                            email == null && picked != null -> {
                                withContext(Dispatchers.IO) { authorize(picked, scope) }
                            }

                            else -> {
                                EngineLog.warn(
                                    "drive auth: consent returned no token (hasResolution=${result.hasResolution()})",
                                )
                                return TokenOutcome.Failed(SourceError.Unknown)
                            }
                        }
                }
            }
        }
        return when (val authorized = step) {
            is Authorized.Granted -> {
                TokenOutcome.Granted(authorized.token)
            }

            is Authorized.Failed -> {
                TokenOutcome.Failed(authorized.error)
            }

            is Authorized.NeedsConsent -> {
                EngineLog.warn("drive auth: consent exceeded $MAX_RESOLUTIONS steps")
                TokenOutcome.Failed(SourceError.Unknown)
            }
        }
    }

    override fun rememberAccount(email: String) {
        prefs.edit().putString(LAST_ACCOUNT, email).apply()
    }

    override suspend fun signOut() {
        withContext(Dispatchers.IO) {
            media.cached?.token?.let(media::invalidate)
            appDataTokens.cached?.token?.let(appDataTokens::invalidate)
        }
        forget()
    }

    private fun forget() {
        media.cached = null
        appDataTokens.cached = null
        prefs.edit().remove(ACCOUNT).apply()
        signedIn.value = null
    }

    // Naming the account keeps a phone with several accounts on it.
    private fun authorize(email: String?, scope: Scope): Authorized =
        try {
            val request =
                AuthorizationRequest
                    .builder()
                    .setRequestedScopes(listOf(scope))
                    .apply { if (!email.isNullOrEmpty()) setAccount(Account(email, GOOGLE_ACCOUNT)) }
                    .build()
            val result: AuthorizationResult = Tasks.await(client.authorize(request), WAIT, TimeUnit.SECONDS)
            val intent = result.pendingIntent?.intentSender
            when {
                result.hasResolution() && intent != null -> Authorized.NeedsConsent(intent)
                else -> result.accessToken?.let(Authorized::Granted) ?: Authorized.Failed(SourceError.Unknown)
            }
        } catch (e: ExecutionException) {
            val api = e.cause as? ApiException
            if (api != null) EngineLog.warn("drive auth: authorize failed (status=${api.statusCode})")
            Authorized.Failed(api?.toSourceError() ?: SourceError.Unknown)
        } catch (_: TimeoutException) {
            Authorized.Failed(SourceError.Offline)
        }

    private sealed interface TokenOutcome {
        class Granted(val token: String) : TokenOutcome

        data object Cancelled : TokenOutcome

        class Failed(val error: SourceError) : TokenOutcome
    }

    private sealed interface Authorized {
        class Granted(val token: String) : Authorized

        class NeedsConsent(val intent: IntentSender) : Authorized

        class Failed(val error: SourceError) : Authorized
    }

    private companion object {
        const val PREFS = "drive_auth"
        const val ACCOUNT = "account"
        const val LAST_ACCOUNT = "last_account"
        const val GOOGLE_ACCOUNT = "com.google"

        /** Play services answers within seconds; a minute means it is stuck. */
        const val WAIT = 60L

        /** Account picker plus scope consent when Play Services splits the two. */
        const val MAX_RESOLUTIONS = 2

        /** Short of the hour Google's tokens last, so one is never used as it expires. */
        val TOKEN_LIFE: Duration = Duration.ofMinutes(45)

        val DRIVE_READONLY = Scope("https://www.googleapis.com/auth/drive.readonly")

        val DRIVE_APPDATA = Scope("https://www.googleapis.com/auth/drive.appdata")
    }
}

private fun ApiException.toSourceError() =
    when (statusCode) {
        CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT -> SourceError.Offline
        else -> SourceError.Unknown
    }

private fun fixed(token: String) =
    object : TokenProvider {
        override fun token() = Token.Granted(token)

        override fun invalidate(token: String) = Unit
    }
