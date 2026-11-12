// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What this device's keys give turning sync on; the Android engine keeps them under the Keystore. */
interface UnlockKeys {
    /** This device's passphrase key, when one is kept. */
    fun kept(): BackupKey?

    /** The passphrase kept here, when it can be read now; null when there is none or it is locked. */
    fun keptPassphrase(): Passphrase?

    /** Whether the user was shown the passphrase kept here, so it may start a library. */
    fun passphraseKnown(): Boolean

    /** Makes [passphrase], whose key is [key], this device's. */
    fun adopt(passphrase: Passphrase, key: BackupKey)
}

/**
 * Turning sync on, in two halves, so the user's switch never waits on the slow part:
 * [request] records the ask and returns at once (it reads nothing on Drive and derives no
 * key), and [join], the pipeline's Unlock stage, reads the library's keyring and derives
 * the passphrase's key (scrypt, seconds on a phone), then joins or starts the library as
 * [joinLibrary] does. [state] says how it stands.
 *
 * @example
 *   unlock.request(passphrase)       // the switch flips; returns at once
 *   val state = unlock.join()        // later, in the pipeline: State.On, or State.NeedsKey
 */
class Unlock(private val data: AppData, private val keys: UnlockKeys) {
    /** How turning on stands. */
    sealed interface State {
        data object Asked : State

        /** Joined or started: [ready] holds the library's key. */
        class On(val ready: Joined.Ready) : State

        data class NeedsKey(val libraryExists: Boolean, val wrong: Boolean) : State

        /** The data on Drive was made by a newer app, or is damaged: [reason] says. */
        data class Refused(val reason: String) : State

        data class Failed(val error: SourceError) : State
    }

    private val current = MutableStateFlow<State?>(null)

    /** Null when it wasn't asked for, or was cancelled. */
    val state: StateFlow<State?> = current.asStateFlow()

    /** The passphrase the user gave, held in memory until [join] has tried it. */
    @Volatile private var given: Passphrase? = null

    /** Asks to turn sync on with [passphrase], or with this device's own key or passphrase. */
    fun request(passphrase: Passphrase?) {
        given = passphrase
        current.value = State.Asked
    }

    fun cancel() {
        given = null
        current.value = null
    }

    /**
     * Joins the library's data on Drive, or starts it, as asked ([request]); the passphrase
     * that opens it becomes this device's. Drive failures that pass by themselves (offline,
     * rate limited) leave the ask in place and throw, so a later run tries again.
     *
     * @return the state it settled in.
     * @throws SourceException when Drive can't be reached for now.
     */
    fun join(): State {
        val passphrase = given
        val kept = keys.kept()
        val tried = passphrase ?: keys.keptPassphrase()
        val joined =
            try {
                joinLibrary(data, kept, tried, startWith = kept?.takeIf { keys.passphraseKnown() })
            } catch (e: SourceException) {
                if (e.error == SourceError.Offline || e.error == SourceError.RateLimited) throw e
                return settle(State.Failed(e.error))
            }
        return settle(
            when (joined) {
                is Joined.Ready -> {
                    // Opened with a passphrase, not with the key kept here: it becomes this device's.
                    if (tried != null && (kept == null || !joined.passphraseKey.sameAs(kept))) {
                        keys.adopt(tried, joined.passphraseKey)
                    }
                    State.On(joined)
                }

                is Joined.NeedsPassphrase -> {
                    State.NeedsKey(joined.libraryExists, wrong = false)
                }

                // This device's own passphrase is another one: ask, rather than say the user typed it wrong.
                Joined.WrongPassphrase -> {
                    State.NeedsKey(libraryExists = true, wrong = passphrase != null)
                }

                is Joined.Invalid -> {
                    State.Refused(joined.reason)
                }
            },
        )
    }

    private fun settle(state: State): State {
        given = null
        current.value = state
        return state
    }
}
