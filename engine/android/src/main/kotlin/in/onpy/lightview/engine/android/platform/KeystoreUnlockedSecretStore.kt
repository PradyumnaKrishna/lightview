// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import android.app.KeyguardManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import `in`.onpy.lightview.engine.common.UnlockedSecretStore
import `in`.onpy.lightview.engine.common.UnlockedSecretStore.Read
import java.io.File
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Bound to user authentication so background work can't read it: it holds the recovery key, which
 * nothing in the background needs. A phone without a screen lock has nothing to bind to, so the
 * secret is kept as [KeystoreSecretStore] keeps its own. File layout: 12-byte IV, then ciphertext
 * with its 16-byte tag.
 */
internal class KeystoreUnlockedSecretStore(
    context: Context,
    private val file: File,
    private val keys: SecretKeyring = UnlockedSecretKeyring(context),
) : UnlockedSecretStore {
    override fun save(text: String): Boolean =
        try {
            SealedFiles.write(file, SealedFiles.encrypt(keyForSave(), text))
            true
        } catch (_: UserNotAuthenticatedException) {
            false
        } catch (_: KeyPermanentlyInvalidatedException) {
            keys.forget()
            keys.generate()
            save(text)
        }

    override fun load(): Read {
        val sealed = SealedFiles.read(file) ?: return Read.None
        return try {
            val key = keys.existing() ?: return Read.None
            Read.Value(SealedFiles.decrypt(key, sealed))
        } catch (_: UserNotAuthenticatedException) {
            Read.Locked
        } catch (_: KeyPermanentlyInvalidatedException) {
            // The screen lock was removed or reset: what it protected is gone for good.
            keys.forget()
            delete()
            Read.None
        } catch (_: GeneralSecurityException) {
            Read.None
        } catch (_: ProviderException) {
            Read.None
        } catch (_: IllegalArgumentException) {
            Read.None
        }
    }

    fun delete() {
        file.delete()
    }

    // Only this file depends on the unlocked alias; sibling secrets belong to the shared alias.
    private fun keyForSave(): SecretKey {
        keys.existing()?.let { return it }
        check(!file.isFile) {
            "Refusing to replace a missing unlocked Keystore key while ${file.name} exists"
        }
        return keys.generate()
    }
}

private class UnlockedSecretKeyring(context: Context) : SecretKeyring {
    private val keyguard = context.getSystemService(KeyguardManager::class.java)

    override fun existing(): SecretKey? = existingSecretKey(ALIAS)

    override fun generate(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, SealedFiles.KEYSTORE).run {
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

    override fun forget() {
        forgetSecretKey(ALIAS)
    }

    private companion object {
        const val ALIAS = "lightview.secrets.unlocked"

        // Long enough for the turn-on and change flows after their credential prompt.
        const val UNLOCK_SECONDS = 120
    }
}
