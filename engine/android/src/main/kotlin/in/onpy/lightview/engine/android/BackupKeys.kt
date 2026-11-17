// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.backup.BackupCipher
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.BackupRefusal
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.io.readBytesUpTo
import `in`.onpy.lightview.engine.sync.NewPassphrase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.InputStream
import java.util.Base64
import java.util.UUID

/**
 * Two entries, because they need different protection: the derived key in [store], readable in
 * the background for backups and sync, and the passphrase in [passphrases], readable only
 * shortly after the user unlocks.
 *
 * Two entries, because they need different protection:
 * - [store] (readable in the background): `{"key": <BackupKey, base64>, "id": <random>}`,
 *   what backups and sync use. Nothing in the background needs the passphrase itself.
 * - [passphrases] (readable only shortly after the user unlocks): `{"id": …, "text": …}`,
 *   the passphrase as shown, for Settings › Recovery key and for entering it on another
 *   device. It never leaves the phone.
 *
 * The shared `id` pairs them: the passphrase is written first, then the key with its id,
 * each with one rename, so a crash in between leaves a passphrase no key names, which reads
 * as unknown, never as another key's. Writes are serialised. An entry from an early build
 * holds the passphrase beside the key; it moves into [passphrases] the first time it is
 * read after an unlock. One from an early build is the key alone: its passphrase was never kept.
 */
internal class BackupKeys(private val store: SecretStore, private val passphrases: UnlockedSecretStore) {
    /** The kept key, the id of its passphrase, and the passphrase of an entry from beta02. */
    private class Kept(val key: BackupKey, val id: String?, val legacy: Passphrase?)

    @Volatile private var cached: Kept? = null

    @Volatile private var offered: Passphrase? = null

    fun newPassphrase(): Passphrase = Passphrase.random().also { offered = it }

    fun hasPassphrase(): Boolean = load() != null

    /**
     * Only a strong passphrase the engine made is ever set anew, never one passed in.
     *
     * @return null when none was offered since (nothing changes).
     */
    suspend fun setPassphrase(): NewPassphrase? {
        val passphrase = offered?.takeIf { it.isStrong() } ?: return null
        return withContext(Dispatchers.Default) {
            BackupKey.derive(passphrase).let {
                keep(it, passphrase)
                offered = null
                NewPassphrase(it, passphrase)
            }
        }
    }

    fun adopt(passphrase: Passphrase, key: BackupKey) = keep(key, passphrase)

    /** For when another device rotated the library's key: the passphrase stays unknown here until entered. */
    @Synchronized
    fun adoptKey(key: BackupKey) {
        store.save(keyEntry(key, null))
        cached = null
    }

    /** Whether this phone knows its passphrase, without reading it (no unlock needed). */
    fun passphraseKnown(): Boolean = load()?.let { it.id != null || it.legacy != null } == true

    @Synchronized
    fun passphrase(): PassphraseRead {
        val kept = load() ?: return PassphraseRead.Unknown
        kept.legacy?.let { legacy ->
            // From beta02: moved under the unlock-bound key now that the user unlocked.
            if (passphrases.save(entry(ID_LEGACY, legacy))) store.save(keyEntry(kept.key, ID_LEGACY))
            cached = null
            return PassphraseRead.Known(legacy)
        }
        val id = kept.id ?: return PassphraseRead.Unknown
        return when (val read = passphrases.load()) {
            UnlockedSecretStore.Read.Locked -> {
                PassphraseRead.Locked
            }

            UnlockedSecretStore.Read.None -> {
                PassphraseRead.Unknown
            }

            is UnlockedSecretStore.Read.Value -> {
                val o = JSONObject(read.text)
                Passphrase.parse(o.getString("text")).takeIf { o.getString("id") == id }?.let(PassphraseRead::Known)
                    ?: PassphraseRead.Unknown
            }
        }
    }

    fun kept(): BackupKey? = load()?.key

    @Synchronized
    private fun load(): Kept? = cached ?: store.load()?.let(::decode)?.also { cached = it }

    @Synchronized
    private fun keep(key: BackupKey, passphrase: Passphrase) {
        val id = UUID.randomUUID().toString()
        val known = passphrases.save(entry(id, passphrase))
        store.save(keyEntry(key, id.takeIf { known }))
        cached = null
    }

    private fun entry(id: String, passphrase: Passphrase) =
        JSONObject().put("id", id).put("text", passphrase.text).toString()

    private fun keyEntry(key: BackupKey, id: String?) =
        JSONObject()
            .put("key", Base64.getEncoder().encodeToString(key.encode()))
            .apply { if (id != null) put("id", id) }
            .toString()

    private fun decode(text: String): Kept =
        if (text.startsWith("{")) {
            val o = JSONObject(text)
            Kept(
                BackupKey.decode(Base64.getDecoder().decode(o.getString("key"))),
                o.optString("id").ifEmpty { null },
                Passphrase.parse(o.optString("passphrase")),
            )
        } else {
            Kept(BackupKey.decode(Base64.getDecoder().decode(text)), null, null)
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
                    // Same passphrase under another salt: a file made before this phone rejoined.
                    (passphrase ?: (passphrase() as? PassphraseRead.Known)?.passphrase)
                        ?.let { BackupKey.derive(it, salt, logN) }
                        .also { derived = it }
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
                Plain.Shut(Refusal.Invalid(BackupRefusal.Damaged))
            }
        }
    }

    private companion object {
        const val MAGIC_BYTES = 8

        /** The id a passphrase moved from a beta02 entry is kept under. */
        const val ID_LEGACY = "beta02"
    }
}

/** What reading the recovery key found ([Backups.passphrase]). */
sealed interface PassphraseRead {
    data class Known(val passphrase: Passphrase) : PassphraseRead

    /** The user hasn't unlocked in the last two minutes. */
    data object Locked : PassphraseRead

    /** This phone doesn't know it: set before recovery keys were kept, or lost with the screen lock. */
    data object Unknown : PassphraseRead
}
