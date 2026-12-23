// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.auth.google

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import com.google.android.gms.common.api.internal.ApiKey
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import `in`.onpy.lightview.engine.library.connections.SignInResult
import `in`.onpy.lightview.engine.source.SourceError
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals

class DriveAuthTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun clearPrefs() {
        context
            .getSharedPreferences("drive_auth", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun followsSecondResolutionWhenAccountPickerAndConsentAreSplit() =
        runBlocking {
            val picker = pendingIntent(1)
            val consent = pendingIntent(2)
            val client =
                FakeAuthorizationClient(
                    authorizeResults =
                        ArrayDeque(
                            listOf(
                                AuthorizationResult(null, null, null, emptyList(), null, picker),
                            ),
                        ),
                    intentResults =
                        ArrayDeque(
                            listOf(
                                Result.success(AuthorizationResult(null, null, null, emptyList(), null, consent)),
                                Result.success(AuthorizationResult(null, "tok-123", null, emptyList(), null, null)),
                            ),
                        ),
                )
            val auth = DriveAuth(context, client = client, accountEmail = { "user@example.com" })
            var prompts = 0
            val result =
                auth.signIn {
                    prompts++
                    Intent()
                }
            assertEquals(2, prompts)
            assertEquals(SignInResult.SignedIn("user@example.com"), result)
        }

    @Test
    fun surfacesNonCancelApiExceptionFromReturnedIntent() =
        runBlocking {
            val consent = pendingIntent(3)
            val client =
                FakeAuthorizationClient(
                    authorizeResults =
                        ArrayDeque(
                            listOf(
                                AuthorizationResult(null, null, null, emptyList(), null, consent),
                            ),
                        ),
                    intentResults =
                        ArrayDeque(
                            listOf(
                                Result.failure(ApiException(Status(CommonStatusCodes.NETWORK_ERROR))),
                            ),
                        ),
                )
            val auth = DriveAuth(context, client = client, accountEmail = { "user@example.com" })
            val result = auth.signIn { Intent() }
            assertEquals(SignInResult.Failed(SourceError.Offline), result)
        }

    @Test
    fun treatsNullIntentOrCanceledStatusAsCancelled() =
        runBlocking {
            val consent = pendingIntent(4)
            val client =
                FakeAuthorizationClient(
                    authorizeResults =
                        ArrayDeque(
                            listOf(
                                AuthorizationResult(null, null, null, emptyList(), null, consent),
                                AuthorizationResult(null, null, null, emptyList(), null, consent),
                            ),
                        ),
                    intentResults =
                        ArrayDeque(
                            listOf(
                                Result.failure(ApiException(Status(CommonStatusCodes.CANCELED))),
                            ),
                        ),
                )
            val auth = DriveAuth(context, client = client, accountEmail = { "user@example.com" })
            assertEquals(SignInResult.Cancelled, auth.signIn { null })
            assertEquals(SignInResult.Cancelled, auth.signIn { Intent() })
        }

    private fun pendingIntent(code: Int): PendingIntent =
        PendingIntent.getActivity(context, code, Intent(), PendingIntent.FLAG_IMMUTABLE)

    private class FakeAuthorizationClient(
        private val authorizeResults: ArrayDeque<AuthorizationResult>,
        private val intentResults: ArrayDeque<Result<AuthorizationResult>>,
    ) : AuthorizationClient {
        override fun authorize(request: AuthorizationRequest): Task<AuthorizationResult> =
            Tasks.forResult(authorizeResults.removeFirst())

        override fun getAuthorizationResultFromIntent(intent: Intent?): AuthorizationResult =
            intentResults.removeFirst().getOrThrow()

        override fun revokeAccess(request: RevokeAccessRequest): Task<Void> = Tasks.forResult(null)

        override fun clearToken(request: ClearTokenRequest): Task<Void> = Tasks.forResult(null)

        override fun getApiKey(): ApiKey<com.google.android.gms.auth.api.identity.zba> = error("unused")
    }
}
