// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.Passphrase

/**
 * What the user asked of the library's keys that the pipeline's Unlock stage publishes:
 * decided on the phone when the user acted, published to Drive later, and done once Drive
 * shows it done ([KeyIntents.satisfied]).
 */
sealed interface KeyIntent {
    val id: Long

    /** A null [passphrase] joins with this device's own key. */
    data class TurnOn(override val id: Long, val passphrase: Passphrase?) : KeyIntent

    /**
     * Remove device [stream] from the library. [newRecoveryKey] is the recovery key drawn when
     * the user asked, already this device's and shown to the user, under which the library
     * goes on; null before the library signs, when removing only tidies.
     */
    data class Remove(override val id: Long, val stream: String, val newRecoveryKey: NewPassphrase?) : KeyIntent

    /** Make [newRecoveryKey], already this device's and shown to the user, the library's. */
    data class ChangeKey(override val id: Long, val newRecoveryKey: NewPassphrase) : KeyIntent
}

/** The key intents waiting for the Unlock stage, and how it reports on each. */
interface KeyIntents {
    fun pending(): List<KeyIntent>

    fun satisfied(id: Long)

    /**
     * A problem that passes (Drive unreachable or full) is tried again after a backoff; any other
     * fails it for good.
     */
    fun failed(id: Long, problem: SyncProblem)
}
