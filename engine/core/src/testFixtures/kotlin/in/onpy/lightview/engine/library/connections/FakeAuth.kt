// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import kotlinx.coroutines.flow.MutableStateFlow

/** Signed in as [email], with [token] for the media and sync's folder alike; signing out forgets the account. */
class FakeAuth(private val token: String, email: String = "user@example.com") : Auth {
    override val account = MutableStateFlow<DriveAccount?>(DriveAccount(email))

    override val lastAccount: String = email

    override val appData: TokenProvider = this

    override fun token() = account.value?.let { Token.Granted(token) } ?: Token.SignInNeeded

    override fun invalidate(token: String) = Unit

    override suspend fun signOut() {
        account.value = null
    }
}
