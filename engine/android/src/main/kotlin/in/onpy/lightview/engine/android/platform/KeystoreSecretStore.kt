// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.common.replaceThrough
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The key needs no screen lock, so background indexing can read while the phone is locked.
 * File layout: 12-byte IV, then ciphertext with its 16-byte tag.
 */
internal class KeystoreSecretStore(private val file: File, private val keys: SecretKeyring = SharedSecretKeyring) :
    SecretStore {
    override fun save(text: String) {
        SealedFiles.write(file, SealedFiles.encrypt(keyForSave(), text))
    }

    override fun load(): String? =
        SealedFiles.read(file)?.let { sealed ->
            try {
                val key = keys.existing() ?: return null
                SealedFiles.decrypt(key, sealed)
            } catch (_: GeneralSecurityException) {
                null
            } catch (_: ProviderException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    override fun delete() {
        file.delete()
    }

    // A missing alias can be a transient Keystore failure; replacing its key would make every existing
    // secret sealed under the alias unreadable.
    private fun keyForSave(): SecretKey {
        keys.existing()?.let { return it }
        check(!SealedFiles.anyInDirectory(file, exclude = setOf(SealedFiles.UNLOCKED_FILE))) {
            "Refusing to replace a missing Keystore key while sealed secrets exist"
        }
        return keys.generate()
    }
}

internal interface SecretKeyring {
    fun existing(): SecretKey?

    fun generate(): SecretKey

    fun forget()
}

internal object SealedFiles {
    const val KEYSTORE = "AndroidKeyStore"
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val IV_BYTES = 12
    const val TAG_BITS = 128
    const val TAG_BYTES = TAG_BITS / 8
    const val SUFFIX = ".enc"
    const val UNLOCKED_FILE = "backup.passphrase.enc"

    fun encrypt(key: SecretKey, text: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }
        return cipher.iv + cipher.doFinal(text.toByteArray())
    }

    fun read(file: File): ByteArray? =
        file
            .takeIf { it.isFile }
            ?.readBytes()
            ?.takeIf { it.size >= IV_BYTES + TAG_BYTES }

    fun decrypt(key: SecretKey, sealed: ByteArray): String {
        val cipher =
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            }
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES).decodeToString()
    }

    fun write(file: File, sealed: ByteArray) {
        val temp = File(file.parentFile, "${file.name}.tmp")
        check(file.replaceThrough(temp) { it.write(sealed) }) { "Could not replace ${file.name}" }
    }

    fun anyInDirectory(file: File, exclude: Set<String> = emptySet()): Boolean =
        file.parentFile
            ?.listFiles()
            .orEmpty()
            .any { it.isFile && it.name.endsWith(SUFFIX) && it.name !in exclude }

    fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
}

internal fun existingSecretKey(alias: String): SecretKey? =
    (SealedFiles.keyStore().getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey

internal fun forgetSecretKey(alias: String) {
    SealedFiles.keyStore().deleteEntry(alias)
}

private object SharedSecretKeyring : SecretKeyring {
    override fun existing(): SecretKey? = existingSecretKey(ALIAS)

    override fun generate(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, SealedFiles.KEYSTORE).run {
            init(
                KeyGenParameterSpec
                    .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }

    override fun forget() {
        forgetSecretKey(ALIAS)
    }

    private const val ALIAS = "lightview.secrets"
}
