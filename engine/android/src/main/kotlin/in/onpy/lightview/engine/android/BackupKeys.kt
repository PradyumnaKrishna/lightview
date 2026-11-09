// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.backup.BackupCipher
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.io.readBytesUpTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.InputStream
import java.util.Base64

/**
 * The user's backup passphrase and the key it derives, kept together in one entry under
 * the Keystore once set, and the opening of files it encrypted. The passphrase is kept so
 * the user can see it again (Settings › Backup passphrase, behind the screen lock) and
 * enter it on another device; it never leaves the phone. Files without the envelope (plain
 * ones, by the user's choice) are read as they are.
 *
 * The entry is `{"key": <BackupKey, base64>, "passphrase": <digits>}`, written with one
 * rename, so a passphrase never sits beside another passphrase's key. An entry written
 * by an early build is the key alone (base64): its passphrase was never kept.
 */
internal class BackupKeys(private val store: SecretStore) {
    /** The kept key and, when known, its passphrase. */
    private class Kept(val key: BackupKey, val passphrase: Passphrase?)

    @Volatile private var cached: Kept? = null

    /** A new passphrase to show the user once, in groups of five digits. */
    fun newPassphrase(): Passphrase = Passphrase.random()

    fun hasPassphrase(): Boolean = load() != null

    /** Makes [passphrase] this phone's, with a key of a fresh salt, replacing any before; returns the key. */
    suspend fun setPassphrase(passphrase: Passphrase): BackupKey =
        withContext(Dispatchers.Default) { BackupKey.derive(passphrase).also { keep(it, passphrase) } }

    fun adopt(passphrase: Passphrase, key: BackupKey) = keep(key, passphrase)

    /** The passphrase as the user was shown it, or null when this phone doesn't know it (set before it was kept). */
    fun passphrase(): Passphrase? = load()?.passphrase

    fun kept(): BackupKey? = load()?.key

    @Synchronized
    private fun load(): Kept? = cached ?: store.load()?.let(::decode)?.also { cached = it }

    /** Writes the key and its passphrase as one entry; serialised, so two changes never mix. */
    @Synchronized
    private fun keep(key: BackupKey, passphrase: Passphrase) {
        val entry =
            JSONObject()
                .put("key", Base64.getEncoder().encodeToString(key.encode()))
                .put("passphrase", passphrase.digits)
        store.save(entry.toString())
        cached = Kept(key, passphrase)
    }

    private fun decode(text: String): Kept =
        if (text.startsWith("{")) {
            val o = JSONObject(text)
            Kept(
                BackupKey.decode(Base64.getDecoder().decode(o.getString("key"))),
                Passphrase.parse(o.optString("passphrase")),
            )
        } else {
            Kept(BackupKey.decode(Base64.getDecoder().decode(text)), null)
        }

    sealed interface Plain {
        /** [adopt] keeps the key only when this phone keeps none: a kept key is never swapped silently. */
        class Open(val stream: InputStream, val adopt: () -> Unit = {}) : Plain

        /** Not opened: locked (the user's passphrase is needed), the wrong passphrase, or damaged. */
        class Shut(val refusal: Refusal) : Plain
    }

    fun open(input: InputStream, passphrase: Passphrase?): Plain {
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
                    // A file made with this phone's passphrase but under another salt (made before it rejoined).
                    (passphrase ?: passphrase())?.let { BackupKey.derive(it, salt, logN) }.also { derived = it }
                }
            }
        return when (opened) {
            is BackupCipher.Opened.Open -> {
                Plain.Open(opened.stream) {
                    if (kept == null) derived?.let { key -> passphrase?.let { keep(key, it) } }
                }
            }

            BackupCipher.Opened.Locked -> {
                Plain.Shut(Refusal.Locked)
            }

            BackupCipher.Opened.WrongPassphrase -> {
                Plain.Shut(Refusal.WrongPassphrase)
            }

            BackupCipher.Opened.Damaged -> {
                Plain.Shut(Refusal.Invalid("The file is damaged"))
            }
        }
    }

    private companion object {
        const val MAGIC_BYTES = 8
    }
}
