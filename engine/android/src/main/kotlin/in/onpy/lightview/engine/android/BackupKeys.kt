// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.backup.BackupCipher
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.io.readBytesUpTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.Base64

/**
 * The user's backup key, kept under the Keystore once the passphrase is
 * set, and the opening of files it encrypted: full backups and choices exports alike.
 * Files without the envelope (plain ones, by the user's choice, and older ones)
 * are read as they are.
 */
internal class BackupKeys(private val store: SecretStore) {
    /** A new passphrase to show the user once, in groups of five digits. */
    fun newPassphrase(): String = BackupKey.newPassphrase()

    /** Whether files can be encrypted: the user set their passphrase. */
    fun hasPassphrase(): Boolean = store.load() != null

    /** Keeps the key for [passphrase]; later files need no prompt. */
    suspend fun setPassphrase(passphrase: String) =
        withContext(Dispatchers.Default) { keep(BackupKey.derive(passphrase)) }

    fun kept(): BackupKey? = store.load()?.let { BackupKey.decode(Base64.getDecoder().decode(it)) }

    private fun keep(key: BackupKey) = store.save(Base64.getEncoder().encodeToString(key.encode()))

    sealed interface Plain {
        /** [adopt] keeps the key only when this phone keeps none: a kept key is never swapped silently. */
        class Open(val stream: InputStream, val adopt: () -> Unit = {}) : Plain

        /** Not opened: locked (the user's passphrase is needed), the wrong passphrase, or damaged. */
        class Shut(val refusal: Refusal) : Plain
    }

    fun open(input: InputStream, passphrase: String?): Plain {
        val buffered = input.buffered()
        buffered.mark(MAGIC_BYTES)
        val head = buffered.readBytesUpTo(MAGIC_BYTES)
        buffered.reset()
        if (!BackupCipher.isEncrypted(head)) return Plain.Open(buffered)
        val kept = kept()
        var derived: BackupKey? = null
        val opened =
            BackupCipher.open(buffered) { salt, logN ->
                if (kept != null && kept.salt.contentEquals(salt) && kept.logN == logN) {
                    kept
                } else {
                    passphrase?.let { BackupKey.derive(it, salt, logN) }.also { derived = it }
                }
            }
        return when (opened) {
            is BackupCipher.Opened.Open -> Plain.Open(opened.stream) { if (kept == null) derived?.let(::keep) }
            BackupCipher.Opened.Locked -> Plain.Shut(Refusal.Locked)
            BackupCipher.Opened.WrongPassphrase -> Plain.Shut(Refusal.WrongPassphrase)
            BackupCipher.Opened.Damaged -> Plain.Shut(Refusal.Invalid("The file is damaged"))
        }
    }

    private companion object {
        const val MAGIC_BYTES = 8
    }
}
