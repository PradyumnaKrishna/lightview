// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// Stored and synced values depend on these.
class BytesTest {
    @Test
    fun `hmac is HMAC-SHA256`() {
        val mac = hmac("Jefe".toByteArray(), "what do ya want for nothing?".toByteArray())
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", mac.toHex())
    }

    @Test
    fun `base64 is the standard padded alphabet on one line, and refuses unpadded text`() {
        listOf("", "Zg==", "Zm8=", "Zm9v", "Zm9vYg==", "Zm9vYmE=", "Zm9vYmFy").forEachIndexed { length, encoded ->
            assertEquals(encoded, Base64.encode("foobar".take(length).toByteArray()))
            assertEquals("foobar".take(length), String(Base64.decode(encoded)))
        }
        assertEquals("+/8=", Base64.encode(byteArrayOf(0xfb.toByte(), 0xff.toByte())))
        assertEquals(88, Base64.encode(ByteArray(64)).length)
        assertFailsWith<IllegalArgumentException> { Base64.decode("Zm9vYg") }
    }
}
