// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.library.connections.SignInResult
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.cause
import `in`.onpy.lightview.host.accounts.AccountMessage
import `in`.onpy.lightview.host.accounts.AccountsApi
import `in`.onpy.lightview.host.accounts.CauseMessage
import `in`.onpy.lightview.host.accounts.SignInCancelledMessage
import `in`.onpy.lightview.host.accounts.SignInClientRefusedMessage
import `in`.onpy.lightview.host.accounts.SignInFailedMessage
import `in`.onpy.lightview.host.accounts.SignInMessage
import `in`.onpy.lightview.host.accounts.SignInNoClientMessage
import `in`.onpy.lightview.host.accounts.SignedInMessage

internal class AccountsHost(private val engine: EngineCalls, private val requests: ActivityRequests) : AccountsApi {
    override suspend fun accounts(): List<AccountMessage> =
        engine {
            val signedIn = accounts.signedIn.value
            accounts.known().map { AccountMessage(it, it in signedIn, accountLabels.of(it)) }
        }

    override suspend fun accountPhoto(email: String): String? = engine { accountPhotos.of(email)?.path }

    override suspend fun signIn(account: String?): SignInMessage =
        when (val result = engine { accounts.signIn { drive.signIn(requests.consentScreen, account) } }) {
            is SignInResult.SignedIn -> {
                engine { if (sync.status.value.on) drive.allowAppData(requests.consentScreen, starting = false) }
                SignedInMessage(result.email)
            }

            SignInResult.NoClient -> {
                SignInNoClientMessage()
            }

            SignInResult.ClientRefused -> {
                SignInClientRefusedMessage()
            }

            SignInResult.Cancelled -> {
                SignInCancelledMessage()
            }

            is SignInResult.Failed -> {
                SignInFailedMessage(result.error.cause.toMessage())
            }
        }

    override suspend fun renameAccount(email: String, label: String) = engine { accountLabels.set(email, label) }

    override suspend fun signOut(email: String) = engine { drive.signOut(email) }

    override suspend fun removeAccount(email: String) =
        engine {
            accounts.remove(email) { folders.remove(it, fromLibrary = true) }
            accountLabels.set(email, "")
            accountPhotos.forget(email)
        }
}

private fun Cause.toMessage() =
    when (this) {
        Cause.Offline -> CauseMessage.OFFLINE
        Cause.SignedOut -> CauseMessage.SIGNED_OUT
        Cause.NoPermission -> CauseMessage.NO_PERMISSION
        Cause.NoSpace -> CauseMessage.NO_SPACE
        Cause.Unreadable -> CauseMessage.UNREADABLE
        Cause.Unknown -> CauseMessage.UNKNOWN
    }
