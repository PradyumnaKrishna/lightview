// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.user.ClockTime

/** Decided on the phone when the user acts, published to Drive later, and done once Drive shows it done. */
sealed interface KeyIntent {
    val id: Long

    /** A null [passphrase] joins with this device's own key. */
    data class TurnOn(override val id: Long, val passphrase: Passphrase?) : KeyIntent

    /**
     * Remove device [stream] from the library. [newRecoveryKey] is the recovery key drawn when
     * the user asked, already this device's and shown to the user, under which the library
     * goes on (before key epochs, from the first); null for one asked by a build that drew no
     * key before epochs, which only tidies. [at] is the user's
     * tap: of two recovery keys asked on two devices, the newer is the library's.
     */
    data class Remove(
        override val id: Long,
        val stream: String,
        val newRecoveryKey: NewPassphrase?,
        val at: ClockTime,
    ) : KeyIntent

    data class ChangeKey(override val id: Long, val newRecoveryKey: NewPassphrase, val at: ClockTime) : KeyIntent

    /** [libraryId] is kept here as the membership is gone by then; null when there was none. */
    data class DeleteAll(override val id: Long, val libraryId: String?) : KeyIntent
}

interface KeyIntents {
    fun pending(): List<KeyIntent>

    fun satisfied(id: Long)

    /**
     * A problem that passes (Drive unreachable or full) is tried again after a backoff; any other
     * fails it for good.
     */
    fun failed(id: Long, problem: SyncProblem)
}
