// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * This device's own keys in the library, made on the phone and
 * never sent anywhere: an Ed25519 key it signs every file it writes with ([signFile]), and
 * an X25519 key other members box a new generation of the data key to ([openBox]). Their
 * public halves ([signKey], [boxKey]) are on the device's card ([Card]).
 */
class DeviceKeys private constructor(private val signing: ByteArray, private val boxing: ByteArray) {
    private val signPrivate = Ed25519PrivateKeyParameters(signing, 0)
    private val boxPrivate = X25519PrivateKeyParameters(boxing, 0)

    val signKey: ByteArray = signPrivate.generatePublicKey().encoded

    val boxKey: ByteArray = boxPrivate.generatePublicKey().encoded

    fun sign(message: ByteArray): ByteArray =
        Ed25519Signer().run {
            init(true, signPrivate)
            update(message, 0, message.size)
            generateSignature()
        }

    fun signFile(driveName: String, bytes: ByteArray): Map<String, String> =
        mapOf(SIGNATURE to b64(sign(fileMessage(driveName, bytes))))

    fun openBox(box: ByteArray, associated: ByteArray): ByteArray? {
        if (box.size < KEY_BYTES + NONCE_BYTES + TAG_BITS / 8) return null
        val ephemeral = box.copyOf(KEY_BYTES)
        val key = boxKeyOf(boxPrivate, ephemeral, ephemeral, boxKey) ?: return null
        return try {
            Cipher
                .getInstance("AES/GCM/NoPadding")
                .apply {
                    init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(key, "AES"),
                        GCMParameterSpec(TAG_BITS, box, KEY_BYTES, NONCE_BYTES),
                    )
                    updateAAD(associated)
                }.doFinal(box, KEY_BYTES + NONCE_BYTES, box.size - KEY_BYTES - NONCE_BYTES)
        } catch (_: AEADBadTagException) {
            null
        }
    }

    fun encode(): String = "${b64(signing)}:${b64(boxing)}"

    companion object {
        const val SIGNATURE = "s"

        private const val KEY_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private val random = SecureRandom()

        fun random(): DeviceKeys =
            DeviceKeys(
                ByteArray(KEY_BYTES).also(random::nextBytes),
                ByteArray(KEY_BYTES).also(random::nextBytes),
            )

        fun decode(kept: String): DeviceKeys =
            DeviceKeys(unb64(kept.substringBefore(':')), unb64(kept.substringAfter(':')))

        /**
         * What a file's signature covers: `lightview-file 0x00 <Drive name> 0x00 SHA-256(bytes)`.
         * The bytes name the generation that sealed them, so the generation is covered too.
         */
        fun fileMessage(driveName: String, bytes: ByteArray): ByteArray =
            "lightview-file".toByteArray() + 0.toByte() + driveName.toByteArray() + 0.toByte() +
                MessageDigest.getInstance("SHA-256").digest(bytes)

        fun verify(signKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
            signKey.size == KEY_BYTES &&
                Ed25519Signer().run {
                    init(false, Ed25519PublicKeyParameters(signKey, 0))
                    update(message, 0, message.size)
                    verifySignature(signature)
                }

        fun verifyFile(signKey: ByteArray, file: AppDataFile, bytes: ByteArray): Boolean {
            val signature =
                try {
                    file.properties[SIGNATURE]?.let(::unb64)
                } catch (_: IllegalArgumentException) {
                    null
                } ?: return false
            return verify(signKey, fileMessage(file.name, bytes), signature)
        }

        /**
         * Boxes [plain] for the device whose box key is [to], with [associated] data: an
         * ephemeral X25519 key agreed with [to], HKDF-SHA256 (salt: the ephemeral public key
         * then [to]; info `lightview-member`) to an AES-256 key, then AES-256-GCM with a
         * random nonce. The box is the ephemeral public key, the nonce, then the sealed bytes.
         */
        fun box(to: ByteArray, plain: ByteArray, associated: ByteArray): ByteArray {
            val ephemeral = X25519PrivateKeyParameters(random)
            val ephemeralPublic = ephemeral.generatePublicKey().encoded
            val key = requireNotNull(boxKeyOf(ephemeral, to, ephemeralPublic, to)) { "Not a box key" }
            val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
            val sealed =
                Cipher
                    .getInstance("AES/GCM/NoPadding")
                    .apply {
                        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
                        updateAAD(associated)
                    }.doFinal(plain)
            return ephemeralPublic + nonce + sealed
        }

        /** Null when the agreement is degenerate (a low-order point). */
        private fun boxKeyOf(
            own: X25519PrivateKeyParameters,
            other: ByteArray,
            ephemeral: ByteArray,
            recipient: ByteArray,
        ): ByteArray? {
            if (other.size != KEY_BYTES) return null
            val shared = ByteArray(KEY_BYTES)
            try {
                X25519Agreement().run {
                    init(own)
                    calculateAgreement(X25519PublicKeyParameters(other, 0), shared, 0)
                }
            } catch (_: IllegalStateException) {
                return null
            }
            return ByteArray(KEY_BYTES).also {
                HKDFBytesGenerator(SHA256Digest()).run {
                    init(HKDFParameters(shared, ephemeral + recipient, "lightview-member".toByteArray()))
                    generateBytes(it, 0, it.size)
                }
            }
        }
    }
}

internal fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

internal fun unb64(text: String): ByteArray = Base64.getDecoder().decode(text)
