// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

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
import `in`.onpy.lightview.engine.source.DriveSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.Token
import `in`.onpy.lightview.engine.source.TokenProvider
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

interface DriveAccess : TokenProvider {
    /** "" when Drive didn't give an email; null when signed out. */
    val account: StateFlow<String?>

    /** Kept after signing out: the library's folders are its. */
    val lastAccount: String?

    /** [consent] gives back the consent screen's result, or null when the user closed it. */
    suspend fun signIn(consent: suspend (IntentSender) -> Intent?): SignInResult

    suspend fun signOut()
}

sealed interface SignInResult {
    data class SignedIn(val email: String) : SignInResult

    data object Cancelled : SignInResult

    /** Another account's files would read as gone. */
    data class OtherAccount(val expected: String) : SignInResult

    data class Failed(val error: SourceError) : SignInResult
}

internal object SignedOut : DriveAccess {
    override val account: StateFlow<String?> = MutableStateFlow(null)
    override val lastAccount: String? = null

    override fun token() = Token.SignInNeeded

    override fun invalidate(token: String) = Unit

    override suspend fun signIn(consent: suspend (IntentSender) -> Intent?) =
        SignInResult.Failed(SourceError.AuthExpired)

    override suspend fun signOut() = Unit
}

internal object FakeDriveAccess : DriveAccess {
    override val account: StateFlow<String?> = MutableStateFlow("user@example.com")
    override val lastAccount: String = "user@example.com"

    override fun token() = Token.Granted("token")

    override fun invalidate(token: String) = Unit

    override suspend fun signIn(consent: suspend (IntentSender) -> Intent?) = SignInResult.SignedIn("user@example.com")

    override suspend fun signOut() = Unit
}

/**
 * The user's Google sign-in through Identity's [AuthorizationClient], with the
 * `drive.readonly` scope only. After the one consent, tokens come without the user,
 * in the background too: [token] asks the client again, which refreshes them.
 *
 * Only the account's email is kept (in private preferences, as a label, as "signed in"
 * and to name the account in later requests); tokens live in memory and Play services.
 */
class DriveAuth internal constructor(
    context: Context,
    private val client: AuthorizationClient = Identity.getAuthorizationClient(context),
    private val clock: Clock = Clock.systemUTC(),
) : DriveAccess {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val signedIn = MutableStateFlow(prefs.getString(ACCOUNT, null))
    override val account: StateFlow<String?> = signedIn.asStateFlow()
    override val lastAccount: String? get() = prefs.getString(LAST_ACCOUNT, null)

    /** A token and when it was granted; Google's last an hour. */
    @Volatile private var cached: Pair<String, Instant>? = null

    /** Blocks on Play services; called on Drive's request threads, never the main one. */
    override fun token(): Token {
        val email = signedIn.value ?: return Token.SignInNeeded
        cached?.let { (token, at) ->
            if (Duration.between(at, clock.instant()) <
                TOKEN_LIFE
            ) {
                return Token.Granted(token)
            }
        }
        return when (val authorized = authorize(email)) {
            is Authorized.Granted -> {
                cached = authorized.token to clock.instant()
                Token.Granted(authorized.token)
            }

            // Consent was withdrawn: signed out until the user grants it again.
            is Authorized.NeedsConsent -> {
                forget()
                Token.SignInNeeded
            }

            is Authorized.Failed -> {
                Token.Unavailable(authorized.error)
            }
        }
    }

    override fun invalidate(token: String) {
        if (cached?.first == token) cached = null
        // Play services caches it too; a refused token cleared there is fetched afresh.
        // Not clearing it (Play services stuck or failing) costs one more refusal.
        try {
            Tasks.await(client.clearToken(ClearTokenRequest.builder().setToken(token).build()), WAIT, TimeUnit.SECONDS)
        } catch (_: ExecutionException) {
        } catch (_: TimeoutException) {
        }
    }

    override suspend fun signIn(consent: suspend (IntentSender) -> Intent?): SignInResult {
        val token =
            when (val authorized = withContext(Dispatchers.IO) { authorize(email = null) }) {
                is Authorized.Granted -> {
                    authorized.token
                }

                is Authorized.Failed -> {
                    return SignInResult.Failed(authorized.error)
                }

                is Authorized.NeedsConsent -> {
                    val answer = consent(authorized.intent) ?: return SignInResult.Cancelled
                    try {
                        client.getAuthorizationResultFromIntent(answer).accessToken
                    } catch (e: ApiException) {
                        return if (e.statusCode == CommonStatusCodes.CANCELED) {
                            SignInResult.Cancelled
                        } else {
                            SignInResult.Failed(e.toSourceError())
                        }
                    } ?: return SignInResult.Failed(SourceError.Unknown)
                }
            }
        val email = withContext(Dispatchers.IO) { DriveSource("root", fixed(token)).accountEmail().orEmpty() }
        cached = token to clock.instant()
        prefs
            .edit()
            .putString(ACCOUNT, email)
            .apply { if (email.isNotEmpty()) putString(LAST_ACCOUNT, email) }
            .apply()
        signedIn.value = email
        return SignInResult.SignedIn(email)
    }

    override suspend fun signOut() {
        withContext(Dispatchers.IO) { cached?.first?.let(::invalidate) }
        forget()
    }

    private fun forget() {
        cached = null
        prefs.edit().remove(ACCOUNT).apply()
        signedIn.value = null
    }

    /**
     * One authorization request, classified: a token, the consent screen, or why
     * neither. Naming the [email] signed in keeps a phone with several accounts on it.
     */
    private fun authorize(email: String?): Authorized =
        try {
            val request =
                AuthorizationRequest
                    .builder()
                    .setRequestedScopes(listOf(DRIVE_READONLY))
                    .apply { if (!email.isNullOrEmpty()) setAccount(Account(email, GOOGLE_ACCOUNT)) }
                    .build()
            val result: AuthorizationResult = Tasks.await(client.authorize(request), WAIT, TimeUnit.SECONDS)
            val intent = result.pendingIntent?.intentSender
            when {
                result.hasResolution() && intent != null -> Authorized.NeedsConsent(intent)
                else -> result.accessToken?.let(Authorized::Granted) ?: Authorized.Failed(SourceError.Unknown)
            }
        } catch (e: ExecutionException) {
            Authorized.Failed((e.cause as? ApiException)?.toSourceError() ?: SourceError.Unknown)
        } catch (_: TimeoutException) {
            Authorized.Failed(SourceError.Offline)
        }

    private sealed interface Authorized {
        class Granted(val token: String) : Authorized

        class NeedsConsent(val intent: IntentSender) : Authorized

        class Failed(val error: SourceError) : Authorized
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

    private companion object {
        const val PREFS = "drive_auth"
        const val ACCOUNT = "account"
        const val LAST_ACCOUNT = "last_account"
        const val GOOGLE_ACCOUNT = "com.google"

        /** Play services answers within seconds; a minute means it is stuck. */
        const val WAIT = 60L

        /** Short of the hour Google's tokens last, so one is never used as it expires. */
        val TOKEN_LIFE: Duration = Duration.ofMinutes(45)

        val DRIVE_READONLY = Scope("https://www.googleapis.com/auth/drive.readonly")
    }
}
