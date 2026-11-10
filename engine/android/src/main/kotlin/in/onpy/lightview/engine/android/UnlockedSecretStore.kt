// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.app.KeyguardManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * One secret that only reads and writes for [UNLOCK_SECONDS] after the user unlocked with
 * their screen lock or a strong biometric (the app's credential prompt counts): AES-GCM
 * under a Keystore key bound to user authentication. Unlike [SecretStore], background work
 * can't read it, which is the point: it holds the recovery key's text, which nothing in the
 * background needs.
 *
 * A phone without a screen lock has nothing to bind to: the secret is kept as [SecretStore]
 * keeps its own. Removing the screen lock invalidates the bound key, and the secret is then
 * [Read.None] (the user makes a new recovery key).
 *
 * File layout: 12-byte IV, then ciphertext with its 16-byte tag.
 */
internal class UnlockedSecretStore(context: Context, private val file: File) {
    private val keyguard = context.getSystemService(KeyguardManager::class.java)

    /** What [load] found. */
    sealed interface Read {
        data class Value(val text: String) : Read

        data object None : Read

        /** Kept, but the user hasn't unlocked recently: ask for the screen lock, then read again. */
        data object Locked : Read
    }

    /** Keeps [text]; false when the user hasn't unlocked recently, and then nothing changed. */
    fun save(text: String): Boolean =
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val sealed = cipher.iv + cipher.doFinal(text.toByteArray())
            // Write then rename, so a crash never leaves half a secret.
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeBytes(sealed)
            check(temp.renameTo(file)) { "Could not replace ${file.name}" }
            true
        } catch (_: UserNotAuthenticatedException) {
            false
        } catch (_: KeyPermanentlyInvalidatedException) {
            forgetKey()
            save(text)
        }

    fun load(): Read {
        if (!file.isFile) return Read.None
        val sealed = file.readBytes()
        return try {
            val cipher =
                Cipher.getInstance(TRANSFORMATION).apply {
                    init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
                }
            Read.Value(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES).decodeToString())
        } catch (_: UserNotAuthenticatedException) {
            Read.Locked
        } catch (_: KeyPermanentlyInvalidatedException) {
            // The screen lock was removed or reset: what it protected is gone for good.
            forgetKey()
            delete()
            Read.None
        } catch (_: GeneralSecurityException) {
            Read.None
        }
    }

    fun delete() {
        file.delete()
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec
                    .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .apply {
                        if (keyguard.isDeviceSecure) {
                            setUserAuthenticationRequired(true)
                            setUserAuthenticationParameters(
                                UNLOCK_SECONDS,
                                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                            )
                            // A new fingerprint is the user's choice, not a reason to lose the key.
                            setInvalidatedByBiometricEnrollment(false)
                        }
                    }.build(),
            )
            generateKey()
        }
    }

    private fun forgetKey() {
        KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(ALIAS)
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "lightview.secrets.unlocked"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128

        /** Long enough for the turn-on and change flows after their credential prompt. */
        const val UNLOCK_SECONDS = 120
    }
}
