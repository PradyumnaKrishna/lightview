// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.keys

import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.common.UnlockedSecretStore
import `in`.onpy.lightview.engine.common.b64
import `in`.onpy.lightview.engine.common.optText
import `in`.onpy.lightview.engine.common.randomBytes
import `in`.onpy.lightview.engine.common.unb64
import org.bouncycastle.crypto.generators.SCrypt
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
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
    fun setPassphrase(): NewPassphrase? {
        val passphrase = offered?.takeIf { it.isStrong() } ?: return null
        return BackupKey.derive(passphrase).let {
            adopt(passphrase, it)
            offered = null
            NewPassphrase(it, passphrase)
        }
    }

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
    fun adopt(passphrase: Passphrase, key: BackupKey) {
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
            .put("key", b64(key.encode()))
            .apply {
                if (id != null) put("id", id)
                if (replaced) put("replaced", true)
            }.toString()

    private fun decode(text: String): Kept {
        val o = JSONObject(text)
        return Kept(
            BackupKey.decode(unb64(o.getString("key"))),
            o.optString("id").ifEmpty { null },
            o.optBoolean("replaced"),
        )
    }
}

sealed interface PassphraseRead {
    data class Known(val passphrase: Passphrase) : PassphraseRead

    /** The user hasn't unlocked in the last two minutes. */
    data object Locked : PassphraseRead

    data object Unknown : PassphraseRead
}

/**
 * Crockford's base32, about 120 bits. Only the upper-case [text] is ever derived, so its
 * strength is what the check value and Drive's key epochs rely on; [parse] reads O, I and L as 0, 1, 1.
 */
@JvmInline
value class Passphrase private constructor(val text: String) {
    override fun toString() = "Passphrase(…)"

    companion object {
        const val LENGTH = 24

        const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        fun parse(text: String): Passphrase? {
            val bare = text.filterNot { it == ' ' || it == '-' }
            val normal =
                bare
                    .uppercase()
                    .map {
                        when (it) {
                            'O' -> '0'
                            'I', 'L' -> '1'
                            else -> it
                        }
                    }.joinToString("")
            return normal.takeIf { n -> n.length == LENGTH && n.all { it in ALPHABET } }?.let(::Passphrase)
        }

        /** Drawn again until [isStrong], which costs under one bit of entropy. */
        fun random(): Passphrase {
            val random = SecureRandom()
            while (true) {
                val drawn = Passphrase((1..LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString(""))
                if (drawn.isStrong()) return drawn
            }
        }

        private const val DISTINCT = 11

        private const val RUN = 4
    }

    /** Asked only of new passphrases, never when opening data. */
    fun isStrong(): Boolean {
        if (text.length != LENGTH || text.any { it !in ALPHABET }) return false
        if (text.toSet().size < DISTINCT) return false
        val steps = text.zipWithNext { a, b -> ALPHABET.indexOf(b) - ALPHABET.indexOf(a) }
        return steps.windowed(RUN - 1).none { w -> w.all { it == 0 } || w.all { it == 1 } || w.all { it == -1 } }
    }
}

/** Derived once and kept under the Keystore, so backups need no prompt; a restore derives it again. */
class BackupKey internal constructor(internal val bytes: ByteArray, val salt: ByteArray, val logN: Int) {
    companion object {
        /** scrypt's cost: N = 2^16, r = 8, p = 1, about 64 MB and a second on a phone. */
        const val LOG_N = 16
        internal const val SALT_BYTES = 16
        internal const val KEY_BYTES = 32

        fun derive(passphrase: Passphrase, salt: ByteArray = randomBytes(SALT_BYTES), logN: Int = LOG_N): BackupKey =
            BackupKey(SCrypt.generate(passphrase.text.toByteArray(), salt, 1 shl logN, 8, 1, KEY_BYTES), salt, logN)

        fun decode(kept: ByteArray): BackupKey =
            BackupKey(
                kept.copyOfRange(SALT_BYTES + 1, kept.size),
                kept.copyOfRange(0, SALT_BYTES),
                kept[SALT_BYTES].toInt(),
            )
    }

    internal fun encode(): ByteArray = salt + byteArrayOf(logN.toByte()) + bytes

    fun sameAs(other: BackupKey): Boolean =
        logN == other.logN && salt.contentEquals(other.salt) && MessageDigest.isEqual(bytes, other.bytes)
}

class NewPassphrase internal constructor(internal val key: BackupKey, val passphrase: Passphrase?) {
    internal fun toJson(): JSONObject =
        JSONObject()
            .put("passphraseKey", b64(key.encode()))
            .apply { passphrase?.let { put("passphrase", it.text) } }

    companion object {
        fun fromJson(o: JSONObject): NewPassphrase =
            NewPassphrase(
                BackupKey.decode(unb64(o.getString("passphraseKey"))),
                o.optText("passphrase")?.let(Passphrase::parse),
            )
    }
}
