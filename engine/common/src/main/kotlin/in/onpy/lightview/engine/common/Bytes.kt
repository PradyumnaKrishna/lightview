// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

fun ByteArray.toHex(): String = toHexString()

@EngineInternal
fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }
