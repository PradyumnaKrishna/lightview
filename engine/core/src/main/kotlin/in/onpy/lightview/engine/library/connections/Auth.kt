// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import kotlinx.coroutines.flow.StateFlow

/** A signed-in account; [email] is null when Drive didn't give one. */
data class DriveAccount(val email: String?)

/** The Google account's tokens: read-only ones for the media, and [appData]'s for sync's hidden folder. */
interface Auth : TokenProvider {
    /** Null when signed out. */
    val account: StateFlow<DriveAccount?>

    /** Kept after signing out: the library's folders are its. */
    val lastAccount: String?

    /** A grant of its own, so the media tokens stay read-only. */
    val appData: TokenProvider

    suspend fun signOut()
}

sealed interface SignInResult {
    /** [email] is null when Drive didn't give one. */
    data class SignedIn(val email: String?) : SignInResult

    data object Cancelled : SignInResult

    /** Another account's files would read as gone. */
    data class OtherAccount(val expected: String) : SignInResult

    data class Failed(val error: SourceError) : SignInResult
}
