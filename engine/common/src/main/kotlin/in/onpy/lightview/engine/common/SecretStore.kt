// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

/** Encrypted under a key that never leaves the phone; only memory ever holds the readable text. */
interface SecretStore {
    /** A crash leaves the old secret or the new one. */
    fun save(text: String)

    /** Null when none is kept or its key was lost. */
    fun load(): String?

    fun delete()
}

/**
 * Readable only shortly after the user unlocked the phone, so background work can't read it.
 * Removing the screen lock loses it.
 */
interface UnlockedSecretStore {
    sealed interface Read {
        data class Value(val text: String) : Read

        data object None : Read

        /** Ask for the screen lock, then read again. */
        data object Locked : Read
    }

    /** False when the user hasn't unlocked recently, and then nothing changed. */
    fun save(text: String): Boolean

    fun load(): Read
}
