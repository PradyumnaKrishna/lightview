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
 * A shared random `id` pairs them. The passphrase is written first, then the key naming it, so
 * a crash in between leaves a passphrase no key names, which reads as unknown, never as another key's.
 */
internal class BackupKeys(private val store: SecretStore, private val passphrases: UnlockedSecretStore) {
    /** The kept key, the id of its passphrase, and whether it replaced the user's from another device unseen. */
    private class Kept(val key: BackupKey, val id: String?, val replaced: Boolean)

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
        store.save(keyEntry(key, null, stillReplaced(key)))
        cached = null
    }

    fun replaced(): Boolean = load()?.replaced == true

    /** Keeping another key clears the mark; keeping the same one again (its passphrase now known) doesn't. */
    @Synchronized
    fun markReplaced(replaced: Boolean) {
        val kept = load()?.takeIf { it.replaced != replaced } ?: return
        store.save(keyEntry(kept.key, kept.id, replaced))
        cached = null
    }

    fun passphraseKnown(): Boolean = load()?.id != null

    @Synchronized
    fun passphrase(): PassphraseRead {
        val id = load()?.id ?: return PassphraseRead.Unknown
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
        store.save(keyEntry(key, id.takeIf { known }, stillReplaced(key)))
        cached = null
    }

    private fun stillReplaced(key: BackupKey) = load()?.takeIf { it.key.sameAs(key) }?.replaced == true

    private fun entry(id: String, passphrase: Passphrase) =
        JSONObject().put("id", id).put("text", passphrase.text).toString()

    private fun keyEntry(key: BackupKey, id: String?, replaced: Boolean = false) =
        JSONObject()
            .put("key", Base64.getEncoder().encodeToString(key.encode()))
            .apply {
                if (id != null) put("id", id)
                if (replaced) put("replaced", true)
            }.toString()

    private fun decode(text: String): Kept {
        val o = JSONObject(text)
        return Kept(
            BackupKey.decode(Base64.getDecoder().decode(o.getString("key"))),
            o.optString("id").ifEmpty { null },
            o.optBoolean("replaced"),
        )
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
    }
}

/** What reading the recovery key found ([Backups.passphrase]). */
sealed interface PassphraseRead {
    data class Known(val passphrase: Passphrase) : PassphraseRead

    /** The user hasn't unlocked in the last two minutes. */
    data object Locked : PassphraseRead

    data object Unknown : PassphraseRead
}
