// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.data.choices.LibraryFolder
import `in`.onpy.lightview.engine.library.scan.folderWalks
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.drive.Token
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.flow.StateFlow
import java.time.Clock

/** The signed-in Google accounts' tokens: read-only ones for the media, and [appData]'s for sync's hidden folder. */
interface Auth {
    /** The emails of the accounts signed in, in the order they were added. */
    val accounts: StateFlow<List<String>>

    /** An account not signed in gives [Token.SignInNeeded]. */
    fun tokens(account: String): TokenProvider

    /** Of the one account sync keeps its files with. A grant of its own, so the media tokens stay read-only. */
    val appData: TokenProvider

    /** The one account a release before several could be signed in used; the library's folders were its. */
    val formerAccount: String?

    /** Its folders stay, waiting for it to sign in again. */
    suspend fun signOut(account: String)
}

/** The Google accounts the library's Drive folders read through. Blocks on the databases: call on IO. */
class Accounts internal constructor(
    private val auth: Auth,
    private val choices: FolderChoices,
    private val notices: AccessNotices,
    private val database: CatalogDatabase,
    private val clock: Clock,
    private val work: Preference<WorkPreferences>,
    // What an account's folders need once they can be read, or are given to it.
    private val foldersChanged: suspend () -> Unit,
) {
    val signedIn: StateFlow<List<String>> get() = auth.accounts

    /** Signing in adds the account. */
    suspend fun signIn(signIn: suspend () -> SignInResult): SignInResult {
        val result = signIn()
        if (result !is SignInResult.SignedIn) return result
        adoptOlder()
        if (drive.any { it.account == result.email }) foldersChanged()
        return result
    }

    /**
     * Folders from before accounts were kept, here or on a device not updated yet, go to the account that read them,
     * or to the first signed in when none is known. True when any did.
     */
    internal fun adoptOlder(): Boolean {
        val to = reader(null)?.takeIf { it in auth.accounts.value } ?: return false
        val older = drive.filter { it.account == null }
        older.forEach { choices.setAccess(it.key, FolderAccess(to, null, null)) }
        return older.isNotEmpty()
    }

    private fun reader(account: String?): String? = account ?: auth.formerAccount ?: auth.accounts.value.firstOrNull()

    /** Some shown Drive folder's account is signed out: the user is told, while the other folders go on. */
    internal fun signedOut(): AccessAlert.SignedOut? =
        shownReaders()
            .filter { it !in auth.accounts.value }
            .takeIf { it.isNotEmpty() }
            ?.let { AccessAlert.SignedOut(it.filterNotNull().distinct()) }

    /** No shown Drive folder can be read, so nothing that needs the network runs. */
    fun allSignedOut(): Boolean = shownReaders().let { it.isNotEmpty() && it.none(auth.accounts.value::contains) }

    private fun shownReaders(): List<String?> = drive.filter { it.shown }.map { reader(it.account) }

    /** The accounts signed in, then those only the library's folders name. */
    fun known(): List<String> = (auth.accounts.value + drive.mapNotNull { it.account }).distinct()

    /** Alerts the user when Drive needs them: signed out, a folder's access lost, a folder long unchecked. */
    fun checkAccess() {
        notices.show(
            AccessAlert.of(
                signedOut = signedOut(),
                walks = database.runLogQueries.folderWalks(),
                lost = database.scanRunQueries.accessLost().executeAsList(),
                now = clock.instant(),
                paused = work.value.downloadsPaused,
            ),
        )
    }

    /** Takes the account's folders out of the library on every device, then signs it out. */
    suspend fun remove(account: String, removeFolder: suspend (key: String) -> Unit) {
        drive.filter { it.account == account }.forEach { removeFolder(it.key) }
        auth.signOut(account)
    }

    internal fun tokens(account: String?): TokenProvider = reader(account)?.let(auth::tokens) ?: SignedOutTokens

    private val drive: List<LibraryFolder>
        get() = choices.folded().folders.filter { FolderKind.of(it.kind)?.signsIn == true }
}

/** For an account not signed in, or none. */
object SignedOutTokens : TokenProvider {
    override fun token() = Token.SignInNeeded

    override fun invalidate(token: String) = Unit
}

sealed interface SignInResult {
    data class SignedIn(val email: String) : SignInResult

    data object Cancelled : SignInResult

    data class Failed(val error: SourceError) : SignInResult

    /** No Google client is set up yet. */
    data object NoClient : SignInResult

    /** Google refused the client: deleted, disabled or mistyped in the user's project. */
    data object ClientRefused : SignInResult
}
