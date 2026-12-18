// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

fun ByteArray.toHex(): String = toHexString()

internal fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

internal fun randomBytes(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }

internal fun b64(bytes: ByteArray): String = Base64.encode(bytes)

internal fun unb64(text: String): ByteArray = Base64.decode(text)
