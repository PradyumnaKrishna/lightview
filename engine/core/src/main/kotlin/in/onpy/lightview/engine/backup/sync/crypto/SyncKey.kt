// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.crypto

import `in`.onpy.lightview.engine.backup.sync.format.FileKind
import `in`.onpy.lightview.engine.backup.sync.space.AppDataFile
import `in`.onpy.lightview.engine.common.readBytesUpTo
import `in`.onpy.lightview.engine.common.toHex
import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Never stored unwrapped outside the phone's Keystore. Each key epoch adds one.
 *
 * - **Sealing** uses the current key, the head epoch's; **opening** the key the file's
 *   header names ([Opened.OtherKey] when this device doesn't hold it), so files sealed
 *   before a new epoch still open for members.
 * - **Names, tags and item IDs** derive from the first key, the library's root, through
 *   every epoch: nothing is renamed or sent again when the key changes, and every device
 *   computes the same item IDs. A device removed still tells files apart; it reads none
 *   sealed after it was removed.
 */
class DataKey internal constructor(keys: List<Generation>, currentId: String = keys.last().id) {
    class Generation internal constructor(val id: String, internal val bytes: ByteArray)

    /** The root first, then in the order this device took them. */
    val generations: List<Generation> = keys.distinctBy { it.id }

    init {
        require(generations.any { it.id == currentId }) { "The current key is held" }
    }

    private val root = generations.first()

    private val current = generations.first { it.id == currentId }

    val id: String get() = current.id

    val libraryId: String get() = root.id

    fun holds(keyId: String): Boolean = generations.any { it.id == keyId }

    private val sealKeys =
        this.generations.associate {
            it.id to
                SecretKeySpec(derive(it.bytes, "lightview-sync seal"), "AES")
        }
    private val nameKey = derive(root.bytes, "lightview-sync names")
    private val tagKey = derive(root.bytes, "lightview-sync tags")
    private val itemKey = derive(root.bytes, "lightview-sync items")

    /**
     * HMAC-SHA256 under a key of its own, so names reveal nothing and only key holders can tell
     * which file is which.
     */
    fun nameOf(logical: String): String = hmac(nameKey, logical.toByteArray()).toHex()

    /**
     * Every sealed file carries one (not epochs, cards or marks), the same shape on each, so a key
     * holder classifies a whole listing without reading a file, and Google or a stolen token learns
     * nothing from it.
     */
    fun tagOf(kind: FileKind, driveName: String): String =
        hmac(tagKey, kind.wire.toByteArray() + 0.toByte() + driveName.toByteArray()).toHex().take(TAG_HEX)

    fun kindOf(file: AppDataFile): FileKind? =
        file.properties[TAG]?.let { tag -> FileKind.entries.firstOrNull { tagOf(it, file.name) == tag } }

    fun propertiesOf(kind: FileKind, driveName: String): Map<String, String> = mapOf(TAG to tagOf(kind, driveName))

    /**
     * The pack's name and the item's ID are associated data, so an item moved or swapped is
     * refused. Not compressed: items are already (gzip, WebP), and each is read on its own by
     * range.
     */
    fun sealItem(pack: String, itemId: String, plain: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        return nonce + itemCipher(Cipher.ENCRYPT_MODE, current.id, nonce, pack, itemId).doFinal(plain)
    }

    /** An item carries no key ID: each generation is tried, newest first. */
    fun openItem(pack: String, itemId: String, sealed: ByteArray): ByteArray? {
        if (sealed.size < NONCE_BYTES + TAG_BITS / 8) return null
        for (generation in generations.asReversed()) {
            try {
                return itemCipher(Cipher.DECRYPT_MODE, generation.id, sealed.copyOf(NONCE_BYTES), pack, itemId)
                    .doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
            } catch (_: AEADBadTagException) {
            }
        }
        return null
    }

    private fun itemCipher(mode: Int, keyId: String, nonce: ByteArray, pack: String, itemId: String) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, sealKeys.getValue(keyId), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(
                ITEM_MAGIC + keyId.toByteArray() + 0.toByte() + pack.toByteArray() + 0.toByte() + itemId.toByteArray(),
            )
        }

    /**
     * The same on every device of the library, so a device tells what Drive already carries;
     * nothing to anyone else.
     */
    fun itemId(fingerprint: String, kind: String, version: Long): String =
        hmac(itemKey, "$fingerprint\u0000$kind\u0000$version".toByteArray()).toHex().take(ITEM_HEX)

    /**
     * Seals [plain] for a file named [logical] under the current generation: gzip, padded to
     * a power of two of at least 4 KiB so sizes reveal little, then AES-256-GCM with a random
     * nonce. The logical name is inside, and [open] checks it against the file's Drive name,
     * so a renamed or swapped file is refused.
     */
    fun seal(logical: String, plain: ByteArray): ByteArray =
        sealPacked(gzip(JSONObject().put("name", logical).toString().toByteArray() + 0.toByte() + plain))

    internal fun sealPacked(packed: ByteArray): ByteArray {
        val padded =
            ByteBuffer
                .allocate(padTo(Int.SIZE_BYTES + packed.size))
                .putInt(packed.size)
                .put(packed)
                .array()
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val sealed = cipher(Cipher.ENCRYPT_MODE, current.id, nonce).doFinal(padded)
        return MAGIC + byteArrayOf(VERSION) + id.toByteArray().let { byteArrayOf(it.size.toByte()) + it } + nonce +
            sealed
    }

    sealed interface Opened {
        class Open(val logical: String, val plain: ByteArray, val keyId: String) : Opened

        data object OtherKey : Opened

        data object Damaged : Opened
    }

    /**
     * Content that inflates past [most] is [Opened.Damaged], never inflated further: a removed
     * device could plant a small file that inflates to gigabytes, and the writer, whose signature
     * would refuse it, is known only from inside.
     */
    fun open(driveName: String, file: ByteArray, most: Long = FileKind.Copy.most): Opened {
        try {
            if (file.size < MAGIC.size + 2 || !file.copyOf(MAGIC.size).contentEquals(MAGIC) ||
                file[MAGIC.size] != VERSION
            ) {
                return Opened.Damaged
            }
            val idLength = file[MAGIC.size + 1].toInt()
            val idStart = MAGIC.size + 2
            val keyId = String(file, idStart, idLength)
            val generation = generations.firstOrNull { it.id == keyId } ?: return Opened.OtherKey
            val nonceStart = idStart + idLength
            val nonce = file.copyOfRange(nonceStart, nonceStart + NONCE_BYTES)
            val padded =
                ByteBuffer.wrap(
                    cipher(Cipher.DECRYPT_MODE, keyId, nonce).doFinal(
                        file,
                        nonceStart + NONCE_BYTES,
                        file.size - nonceStart - NONCE_BYTES,
                    ),
                )
            val length = padded.int
            if (length < 0 || length > padded.remaining()) return Opened.Damaged
            val unpacked = gunzip(padded.array(), padded.position(), length, most) ?: return Opened.Damaged
            val split = unpacked.indexOf(0)
            val logical = JSONObject(String(unpacked, 0, split)).getString("name")
            if (nameOf(logical) != driveName) return Opened.Damaged
            return Opened.Open(logical, unpacked.copyOfRange(split + 1, unpacked.size), generation.id)
        } catch (_: AEADBadTagException) {
            return Opened.Damaged
        } catch (_: JSONException) {
            return Opened.Damaged
        } catch (_: java.io.IOException) {
            return Opened.Damaged
        } catch (_: java.nio.BufferUnderflowException) {
            return Opened.Damaged
        } catch (_: IndexOutOfBoundsException) {
            return Opened.Damaged
        }
    }

    private fun cipher(mode: Int, keyId: String, nonce: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, sealKeys.getValue(keyId), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(MAGIC + byteArrayOf(VERSION) + keyId.toByteArray())
        }

    fun rotated(): DataKey = DataKey(generations + Generation(UUID.randomUUID().toString(), randomKey()))

    fun plus(other: DataKey): DataKey = DataKey(generations + other.generations, id)

    fun current(keyId: String): DataKey = DataKey(generations, keyId)

    fun holdsAllOf(other: DataKey): Boolean =
        other.generations.all { theirs ->
            generations.firstOrNull { it.id == theirs.id }?.bytes?.contentEquals(theirs.bytes) == true
        }

    fun sameAs(other: DataKey): Boolean =
        id == other.id && generations.size == other.generations.size && holdsAllOf(other)

    fun encode(): String = "@$id;" + generations.joinToString(";") { "${it.id}:${b64(it.bytes)}" }

    companion object {
        fun random(): DataKey = DataKey(listOf(Generation(UUID.randomUUID().toString(), randomKey())))

        fun decode(kept: String): DataKey {
            val parts = kept.split(';')
            val keys = parts.drop(1).map { it.split(':') }.map { Generation(it[0], unb64(it[1])) }
            return DataKey(keys, parts.first().removePrefix("@"))
        }

        internal fun generation(id: String, bytes: ByteArray) = Generation(id, bytes)

        private fun randomKey() = ByteArray(KEY_BYTES).also(random::nextBytes)

        /** HKDF-SHA256 expand of [key], one block, for [label]. */
        private fun derive(key: ByteArray, label: String): ByteArray = hmac(key, label.toByteArray() + 1)

        private val random = SecureRandom()
        private val MAGIC = "LVSYNC".toByteArray()
        private val ITEM_MAGIC = "LVITEM".toByteArray()

        const val TAG = "t"
        private const val TAG_HEX = 16
        private const val ITEM_HEX = 32
        private const val VERSION: Byte = 1
        internal const val KEY_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private const val MIN_SIZE = 4096

        internal fun padTo(bytes: Int): Int = maxOf(MIN_SIZE, Integer.highestOneBit(maxOf(bytes - 1, 1)) shl 1)
    }
}

internal fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

private fun gzip(bytes: ByteArray): ByteArray =
    java.io
        .ByteArrayOutputStream()
        .also { out -> GZIPOutputStream(out).use { it.write(bytes) } }
        .toByteArray()

private fun gunzip(bytes: ByteArray, offset: Int, length: Int, most: Long): ByteArray? {
    val limit = minOf(most, Int.MAX_VALUE - 1L).toInt()
    val plain = GZIPInputStream(bytes.inputStream(offset, length)).use { it.readBytesUpTo(limit + 1) }
    return plain.takeIf { it.size <= limit }
}

enum class TurnOnRefusal { NewerApp, Damaged }
