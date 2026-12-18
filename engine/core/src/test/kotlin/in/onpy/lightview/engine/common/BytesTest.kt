// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

import `in`.onpy.lightview.engine.MemorySecret
import `in`.onpy.lightview.engine.MemoryUnlockedSecret
import `in`.onpy.lightview.engine.backup.keys.BackupKey
import `in`.onpy.lightview.engine.backup.keys.BackupKeys
import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.format.FileKind
import `in`.onpy.lightview.engine.source.crypt.ConfigCheck
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptKeys
import `in`.onpy.lightview.engine.source.crypt.NameEncoding
import `in`.onpy.lightview.engine.source.crypt.NameMode
import kotlin.test.Test
import kotlin.test.assertContentEquals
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
            assertEquals(encoded, b64("foobar".take(length).toByteArray()))
            assertEquals("foobar".take(length), String(unb64(encoded)))
        }
        assertEquals("+/8=", b64(byteArrayOf(0xfb.toByte(), 0xff.toByte())))
        assertEquals(88, b64(ByteArray(64)).length)
        assertFailsWith<IllegalArgumentException> { unb64("Zm9vYg") }
    }

    @Test
    fun `a kept data key names, tags and identifies as it did`() {
        val kept = "@root;root:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
        val key = DataKey.decode(kept)

        assertEquals(kept, key.encode())
        assertEquals("dbed4b147973f052420355db49e6592b4d00c9ffcfbf49c4e388162b48aa4ce0", key.nameOf("dev/phone"))
        assertEquals("9136e6cd71f640bd", key.tagOf(FileKind.Ops, "ops-1"))
        assertEquals("ae6406ee80cb32e48f18d0bb52ce7d01", key.itemId("fingerprint", "master", 1))
    }

    @Test
    fun `a backup key entry is stored and read as it was`() {
        val store = MemorySecret()
        val bytes = ByteArray(16 + 1 + 32) { it.toByte() }
        BackupKeys(store, MemoryUnlockedSecret()).adoptKey(BackupKey.decode(bytes))

        assertEquals("""{"key":"AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMA=="}""", store.load())
        assertContentEquals(bytes, BackupKeys(store, MemoryUnlockedSecret()).kept()!!.encode())
    }

    @Test
    fun `a crypt check is the value it was`() {
        val config = CryptConfig("password", "salt", NameMode.Standard, true, NameEncoding.Base32, ".bin", null)
        assertEquals("5324c19165f29b7d914ae5487a90ef87", ConfigCheck.value(config, CryptKeys.derive(config), "folder"))
    }
}
