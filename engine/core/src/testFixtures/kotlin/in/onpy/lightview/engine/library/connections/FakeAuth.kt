// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import kotlinx.coroutines.flow.MutableStateFlow

/** Every account signed in reads with [token], except those [refused]. */
class FakeAuth(private val token: String, vararg emails: String = arrayOf("user@example.com")) : Auth {
    override val accounts = MutableStateFlow(emails.toList())

    /** Google gives these a token of their own, which the library's Drive doesn't take. */
    var refused: Set<String> = emptySet()

    override var formerAccount: String? = null

    override val appData: TokenProvider = Tokens(emails.firstOrNull().orEmpty())

    override fun tokens(account: String): TokenProvider = Tokens(account)

    override suspend fun signOut(account: String) {
        accounts.value -= account
    }

    private inner class Tokens(private val account: String) : TokenProvider {
        override fun token() =
            when (account) {
                !in accounts.value -> Token.SignInNeeded
                in refused -> Token.Granted("another account's")
                else -> Token.Granted(token)
            }

        override fun invalidate(token: String) = Unit
    }
}
