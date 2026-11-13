// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.io.DocumentVersion
import `in`.onpy.lightview.engine.io.toHex
import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The library's data key: random, the same on every device
 * of the library, and never stored unwrapped outside the phone's Keystore. Everything
 * Light View keeps in Drive's app data is sealed with keys derived from it.
 *
 * [id] names the key, so a file sealed under an older key (after a device was removed) is
 * told apart from a damaged one.
 */
class DataKey internal constructor(val id: String, internal val bytes: ByteArray) {
    private val sealKey = SecretKeySpec(derive("lightview-sync seal"), "AES")
    private val nameKey = derive("lightview-sync names")
    private val tagKey = derive("lightview-sync tags")

    /**
     * The opaque Drive file name for [logical] (`ops/<stream>/<seq>`, `snap/<stream>/<gen>`):
     * HMAC-SHA256 under a key of its own, so names reveal nothing and only key holders can
     * tell which file is which.
     */
    fun nameOf(logical: String): String = hmac(nameKey, logical.toByteArray()).toHex()

    /**
     * The app property `t` of a file of [kind] whose Drive name is [driveName]: 16 hex
     * characters of HMAC-SHA256 under a key of its own. Every file but the keyring carries
     * one, the same shape on each, so a key holder classifies a whole listing without
     * reading a file, and Google or a stolen token learns nothing from it.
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
        return nonce + itemCipher(Cipher.ENCRYPT_MODE, nonce, pack, itemId).doFinal(plain)
    }

    /** The item [sealItem] sealed, or null when [sealed] is not that item of that pack (damaged, moved, another key). */
    fun openItem(pack: String, itemId: String, sealed: ByteArray): ByteArray? =
        try {
            if (sealed.size < NONCE_BYTES + TAG_BITS / 8) {
                null
            } else {
                itemCipher(Cipher.DECRYPT_MODE, sealed.copyOf(NONCE_BYTES), pack, itemId)
                    .doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
            }
        } catch (_: AEADBadTagException) {
            null
        }

    private fun itemCipher(mode: Int, nonce: ByteArray, pack: String, itemId: String) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, sealKey, GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(
                ITEM_MAGIC + id.toByteArray() + 0.toByte() + pack.toByteArray() + 0.toByte() + itemId.toByteArray(),
            )
        }

    /**
     * The same on every device of the library, so a device tells what Drive already carries;
     * nothing to anyone else.
     */
    fun itemId(fingerprint: String, kind: String, version: Long): String =
        hmac(itemKey, "$fingerprint\u0000$kind\u0000$version".toByteArray()).toHex().take(ITEM_HEX)

    private val itemKey = derive("lightview-sync items")

    /**
     * Seals [plain] for a file named [logical]: gzip, padded to a power of two of at least
     * 4 KiB so sizes reveal little, then AES-256-GCM with a random nonce. The logical name
     * is inside, and [open] checks it against the file's Drive name, so a renamed or swapped
     * file is refused.
     */
    fun seal(logical: String, plain: ByteArray): ByteArray {
        val packed = gzip(JSONObject().put("name", logical).toString().toByteArray() + 0.toByte() + plain)
        val padded =
            ByteBuffer
                .allocate(padTo(Int.SIZE_BYTES + packed.size))
                .putInt(packed.size)
                .put(packed)
                .array()
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val sealed = cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(padded)
        return MAGIC + byteArrayOf(VERSION) + id.toByteArray().let { byteArrayOf(it.size.toByte()) + it } + nonce +
            sealed
    }

    sealed interface Opened {
        /** [logical] its name, as sealed; [plain] its content. */
        class Open(val logical: String, val plain: ByteArray) : Opened

        /** Sealed under another key: the library's key was replaced since (a device was removed). */
        data object OtherKey : Opened

        data object Damaged : Opened
    }

    /** Opens a file sealed by [seal], whose Drive name is [driveName]. */
    fun open(driveName: String, file: ByteArray): Opened {
        try {
            if (file.size < MAGIC.size + 2 || !file.copyOf(MAGIC.size).contentEquals(MAGIC) ||
                file[MAGIC.size] != VERSION
            ) {
                return Opened.Damaged
            }
            val idLength = file[MAGIC.size + 1].toInt()
            val idStart = MAGIC.size + 2
            if (String(file, idStart, idLength) != id) return Opened.OtherKey
            val nonceStart = idStart + idLength
            val nonce = file.copyOfRange(nonceStart, nonceStart + NONCE_BYTES)
            val padded =
                ByteBuffer.wrap(
                    cipher(Cipher.DECRYPT_MODE, nonce).doFinal(
                        file,
                        nonceStart + NONCE_BYTES,
                        file.size - nonceStart - NONCE_BYTES,
                    ),
                )
            val packed = ByteArray(padded.int).also { padded.get(it) }
            val unpacked = gunzip(packed)
            val split = unpacked.indexOf(0)
            val logical = JSONObject(String(unpacked, 0, split)).getString("name")
            if (nameOf(logical) != driveName) return Opened.Damaged
            return Opened.Open(logical, unpacked.copyOfRange(split + 1, unpacked.size))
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

    private fun cipher(mode: Int, nonce: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, sealKey, GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(MAGIC + byteArrayOf(VERSION) + id.toByteArray())
        }

    /** HKDF-SHA256 expand of the data key, one block, for [label]. */
    private fun derive(label: String): ByteArray = hmac(bytes, label.toByteArray() + 1)

    /** The key as a device keeps it (under its Keystore): its ID and bytes. */
    fun encode(): String = "$id:${b64(bytes)}"

    companion object {
        /** A new data key, for a library's first device or after a device was removed. */
        fun random(): DataKey = DataKey(UUID.randomUUID().toString(), ByteArray(KEY_BYTES).also(random::nextBytes))

        /** A key [encode] wrote. */
        fun decode(kept: String): DataKey = DataKey(kept.substringBefore(':'), unb64(kept.substringAfter(':')))

        private val random = SecureRandom()
        private val MAGIC = "LVSYNC".toByteArray()
        private val ITEM_MAGIC = "LVITEM".toByteArray()

        /** The app property every file but the keyring carries; see [tagOf]. */
        const val TAG = "t"
        private const val TAG_HEX = 16
        private const val ITEM_HEX = 32
        private const val VERSION: Byte = 1
        private const val KEY_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private const val MIN_SIZE = 4096

        internal fun padTo(bytes: Int): Int = maxOf(MIN_SIZE, Integer.highestOneBit(maxOf(bytes - 1, 1)) shl 1)
    }
}

/**
 * The library's `keyring.json` in Drive's app data: the data
 * key wrapped by the key the user's passphrase derives, with the scrypt parameters to
 * derive it. Not secret on its own; a device with the passphrase unwraps it to join.
 * Changing the passphrase wraps the same key again, so nothing else is re-encrypted.
 */
class Keyring(val salt: ByteArray, val logN: Int, val keyId: String, private val wrapped: ByteArray) {
    fun encode(): String =
        JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("readVersion", VERSION)
            .put(
                "scrypt",
                JSONObject()
                    .put("salt", b64(salt))
                    .put("logN", logN)
                    .put("r", 8)
                    .put("p", 1),
            ).put("keyId", keyId)
            .put("wrapped", b64(wrapped))
            .toString(1)

    /** Whether [passphraseKey] was derived with this keyring's salt and cost, as its wrapping key would be. */
    fun wrappedWith(passphraseKey: BackupKey): Boolean =
        passphraseKey.salt.contentEquals(salt) && passphraseKey.logN == logN

    /** The data key, or null when [passphraseKey] is not the one it was wrapped with (a wrong passphrase). */
    fun unwrap(passphraseKey: BackupKey): DataKey? =
        try {
            val nonce = wrapped.copyOf(NONCE_BYTES)
            val plain =
                Cipher
                    .getInstance("AES/GCM/NoPadding")
                    .apply {
                        init(
                            Cipher.DECRYPT_MODE,
                            SecretKeySpec(passphraseKey.bytes, "AES"),
                            GCMParameterSpec(TAG_BITS, nonce),
                        )
                        updateAAD(aad(keyId))
                    }.doFinal(wrapped, NONCE_BYTES, wrapped.size - NONCE_BYTES)
            DataKey(keyId, plain)
        } catch (_: AEADBadTagException) {
            null
        }

    /** What [decode] made of a file. */
    sealed interface Decoded {
        class Valid(val keyring: Keyring) : Decoded

        /** Made by a newer app, or damaged; [reason] says, for the user. */
        class Invalid(val reason: String) : Decoded
    }

    companion object {
        const val FORMAT = "lightview-keyring"
        const val VERSION = 1

        /** The file's name in app data: fixed, so a joining device finds it. */
        const val FILE = "keyring.json"

        /** A keyring is a few hundred bytes; one larger is damaged, and not read. */
        const val MOST = 4L shl 10

        /** Wraps [key] with [passphraseKey], whose salt and cost the keyring records. */
        fun wrap(key: DataKey, passphraseKey: BackupKey): Keyring {
            val nonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)
            val sealed =
                Cipher
                    .getInstance("AES/GCM/NoPadding")
                    .apply {
                        init(
                            Cipher.ENCRYPT_MODE,
                            SecretKeySpec(passphraseKey.bytes, "AES"),
                            GCMParameterSpec(TAG_BITS, nonce),
                        )
                        updateAAD(aad(key.id))
                    }.doFinal(key.bytes)
            return Keyring(passphraseKey.salt, passphraseKey.logN, key.id, nonce + sealed)
        }

        fun decode(text: String): Decoded =
            try {
                val root = JSONObject(text)
                if (root.optString("format") != FORMAT) {
                    Decoded.Invalid("Light View's data on Drive is damaged")
                } else {
                    when (DocumentVersion.of(root, VERSION, oldest = VERSION)) {
                        DocumentVersion.Readable -> valid(root.getJSONObject("scrypt"), root)
                        DocumentVersion.Newer -> Decoded.Invalid(DocumentVersion.NEWER)
                        DocumentVersion.Older -> Decoded.Invalid("Light View's data on Drive is damaged")
                    }
                }
            } catch (e: JSONException) {
                Decoded.Invalid("Light View's data on Drive is damaged: ${e.message}")
            } catch (e: IllegalArgumentException) {
                // Not base64.
                Decoded.Invalid("Light View's data on Drive is damaged: ${e.message}")
            }

        /**
         * The keyring in [root], checked before anything uses it: scrypt's cost comes from
         * Drive, so only this app's own is accepted (an attacker's could ask for gigabytes).
         */
        private fun valid(scrypt: JSONObject, root: JSONObject): Decoded {
            val salt = unb64(scrypt.getString("salt"))
            val wrapped = unb64(root.getString("wrapped"))
            val keyId = root.getString("keyId")
            val ok =
                scrypt.getInt("logN") == BackupKey.LOG_N &&
                    scrypt.optInt("r", 8) == 8 &&
                    scrypt.optInt("p", 1) == 1 &&
                    salt.size == SALT_BYTES &&
                    wrapped.size == NONCE_BYTES + KEY_BYTES + TAG_BITS / 8 &&
                    KEY_ID.matches(keyId)
            return if (ok) {
                Decoded.Valid(Keyring(salt, BackupKey.LOG_N, keyId, wrapped))
            } else {
                Decoded.Invalid("Light View's data on Drive is damaged")
            }
        }

        private fun aad(keyId: String) = "lightview-keyring $keyId".toByteArray()

        private const val SALT_BYTES = 16
        private const val KEY_BYTES = 32
        private val KEY_ID = Regex("[0-9a-f-]{36}")
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
    }
}

private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

private fun unb64(text: String) = Base64.getDecoder().decode(text)

private fun gzip(bytes: ByteArray): ByteArray =
    java.io
        .ByteArrayOutputStream()
        .also { out -> GZIPOutputStream(out).use { it.write(bytes) } }
        .toByteArray()

private fun gunzip(bytes: ByteArray): ByteArray = GZIPInputStream(bytes.inputStream()).use { it.readBytes() }

/** What [joinLibrary] made of this device's key and the library's keyring. */
sealed interface Joined {
    /**
     * The library's data key; [created] when this device started the library's data on
     * Drive. [passphraseKey] is the key the keyring is wrapped with (the library's salt):
     * the device keeps it, so later checks need no scrypt. [keyring] is its Drive file.
     */
    class Ready(val key: DataKey, val created: Boolean, val passphraseKey: BackupKey, val keyring: AppDataFile) : Joined

    /**
     * A passphrase is needed: to start the library's data when [libraryExists] is false
     * (this device has none set), or to open its keyring (none was given, or this device's
     * key is not the one it was wrapped with: the passphrase was changed elsewhere).
     */
    data class NeedsPassphrase(val libraryExists: Boolean) : Joined

    /** The passphrase given does not open the library's keyring. */
    data object WrongPassphrase : Joined

    /** The keyring was made by a newer app, or is damaged; [reason] says, for the user. */
    class Invalid(val reason: String) : Joined
}

/**
 * Joins this device to the library's data in [data]: unwraps the keyring with [kept] (this
 * device's passphrase key) when it was wrapped with the same salt, else with the key
 * [passphrase] derives with the keyring's salt. A library with no keyring yet gets one: a
 * new data key, wrapped with [startWith], uploaded as [Keyring.FILE].
 *
 * Two devices starting a library at once each upload a keyring; both then follow the one
 * with the smallest key ID, and the other is deleted by the device that made it.
 *
 * @param startWith the key of a passphrase the user has been shown and can enter on
 *   another device; null when there is none, and then starting a library needs one first.
 * @throws in.onpy.lightview.engine.source.SourceException when Drive can't be reached.
 */
fun joinLibrary(data: AppData, kept: BackupKey?, passphrase: Passphrase?, startWith: BackupKey?): Joined {
    var keyrings = keyrings(data)
    if (keyrings.isEmpty()) {
        val passphraseKey = startWith ?: return Joined.NeedsPassphrase(libraryExists = false)
        val key = DataKey.random()
        val id = data.create(Keyring.FILE, Keyring.wrap(key, passphraseKey).encode().toByteArray())
        keyrings = keyrings(data)
        val ours = keyrings.firstOrNull { it.first.id == id }
        if (ours != null && ours == keyrings.first()) {
            return Joined.Ready(key, created = true, passphraseKey, ours.first)
        }
        // Another device started the library at the same moment, and its keyring wins.
        data.delete(id)
        keyrings = keyrings.filterNot { it.first.id == id }
    }
    val (file, decoded) = keyrings.first()
    val keyring =
        when (decoded) {
            is Keyring.Decoded.Invalid -> return Joined.Invalid(decoded.reason)
            is Keyring.Decoded.Valid -> decoded.keyring
        }
    kept?.takeIf(keyring::wrappedWith)?.let { k ->
        keyring.unwrap(k)?.let { return Joined.Ready(it, created = false, k, file) }
    }
    val given = passphrase ?: return Joined.NeedsPassphrase(libraryExists = true)
    val derived = BackupKey.derive(given, keyring.salt, keyring.logN)
    return keyring.unwrap(derived)?.let { Joined.Ready(it, created = false, derived, file) } ?: Joined.WrongPassphrase
}

/**
 * The library's keyrings in [data] with what each holds, the one every device follows
 * first: valid ones by key ID, then damaged ones. Normally there is exactly one.
 */
private fun keyrings(data: AppData): List<Pair<AppDataFile, Keyring.Decoded>> =
    data
        .list(Keyring.FILE)
        .filter { it.name == Keyring.FILE }
        .map { it to readKeyring(data, it) }
        .sortedWith(
            compareBy({
                it.second !is Keyring.Decoded.Valid
            }, { (it.second as? Keyring.Decoded.Valid)?.keyring?.keyId }),
        )

/** The keyring in [file], read and checked; Drive failures are [in.onpy.lightview.engine.source.SourceException]s. */
fun readKeyring(data: AppData, file: AppDataFile): Keyring.Decoded =
    data.read(file.id, Keyring.MOST)?.let { Keyring.decode(String(it)) }
        ?: Keyring.Decoded.Invalid("Light View's data on Drive is damaged")

/** How the library's keyring stands to this device's passphrase key. */
enum class KeyringStanding {
    /** Wrapped with this device's key, and holding the library's data key this device has. */
    InStep,

    /** Its salt and cost are this device's, but it doesn't open with this device's key: damaged or altered. */
    Damaged,

    /** It opens with this device's key but holds another data key: the library's key was replaced. */
    OtherKey,

    /** Unchanged since this device last joined or wrapped it, but this device's passphrase changed since: wrap it again. */
    ChangedHere,

    /** Another device changed the passphrase: the user enters the new one here; never overwritten. */
    ChangedElsewhere,
}

/**
 * Judges [keyring] against [kept], this device's passphrase key, [joinedSalt], the
 * keyring's salt when this device last joined or wrapped it, and [joined], the library's
 * data key as this device holds it. One salt per library: a device keeps the key derived
 * with the keyring's salt, so this needs no scrypt, only unwrapping, which also tells a
 * damaged keyring from one in step (the salt alone would not).
 */
fun standing(keyring: Keyring, kept: BackupKey, joinedSalt: ByteArray, joined: DataKey): KeyringStanding =
    when {
        keyring.wrappedWith(kept) -> {
            val inside = keyring.unwrap(kept)
            when {
                inside == null -> KeyringStanding.Damaged
                inside.id != joined.id || !inside.bytes.contentEquals(joined.bytes) -> KeyringStanding.OtherKey
                else -> KeyringStanding.InStep
            }
        }

        keyring.salt.contentEquals(joinedSalt) -> {
            KeyringStanding.ChangedHere
        }

        else -> {
            KeyringStanding.ChangedElsewhere
        }
    }
