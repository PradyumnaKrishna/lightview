// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.library.scan.folderWalks
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.flow.StateFlow
import java.time.Clock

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

    /** Persists [email] as the library's expected account once [Account.signIn] accepts it. */
    fun rememberAccount(email: String) = Unit

    suspend fun signOut()
}

/** The library's Google account, as its Drive folders need it. Blocks on the catalog: call on IO. */
class Account internal constructor(
    private val auth: Auth,
    private val notices: AccessNotices,
    private val database: CatalogDatabase,
    private val clock: Clock,
    private val work: Preference<WorkPreferences>,
    private val walkNow: suspend () -> Unit,
) {
    /** Refuses another account than the library's: its folder IDs would read every file as gone. */
    suspend fun signIn(signIn: suspend () -> SignInResult): SignInResult {
        val hasDriveFolders = hasDriveFolders()
        val expected = auth.lastAccount?.takeIf { hasDriveFolders }
        val result = signIn()
        if (result !is SignInResult.SignedIn) return result
        if (expected != null && result.email != null && result.email != expected) {
            auth.signOut()
            return SignInResult.OtherAccount(expected)
        }
        result.email?.let(auth::rememberAccount)
        if (hasDriveFolders) walkNow()
        return result
    }

    fun needsSignIn(): Boolean = auth.account.value == null && hasDriveFolders()

    /** Alerts the user when Drive needs them: signed out, a folder's access lost, a folder long unchecked. */
    fun checkAccess() {
        notices.show(
            AccessAlert.of(
                signedIn = auth.account.value != null,
                walks = database.runLogQueries.folderWalks(),
                lost = database.scanRunQueries.accessLost().executeAsList(),
                now = clock.instant(),
                paused = work.value.downloadsPaused,
            ),
        )
    }

    suspend fun signOut() = auth.signOut()

    private fun hasDriveFolders(): Boolean =
        database.librarySourceQueries
            .all()
            .executeAsList()
            .any { FolderKind.of(it.kind)?.signsIn == true }
}

sealed interface SignInResult {
    /** [email] is null when Drive didn't give one. */
    data class SignedIn(val email: String?) : SignInResult

    data object Cancelled : SignInResult

    /** Another account's files would read as gone. */
    data class OtherAccount(val expected: String) : SignInResult

    data class Failed(val error: SourceError) : SignInResult

    /** No Google client is set up yet. */
    data object NoClient : SignInResult

    /** Google refused the client: deleted, disabled or mistyped in the user's project. */
    data object ClientRefused : SignInResult
}
