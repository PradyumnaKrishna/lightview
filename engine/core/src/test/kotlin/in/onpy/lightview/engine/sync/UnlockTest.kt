// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class UnlockTest {
    private val passphrase = Passphrase.parse("123456789012345678901234567890")!!

    /** Drive's app data, counting what is read of it. */
    private class Counted(private val drive: FakeAppData) : AppData by drive {
        var reads = 0

        override fun list(prefix: String): List<AppDataFile> = drive.list(prefix).also { reads++ }

        override fun read(id: String, most: Long): ByteArray? = drive.read(id, most).also { reads++ }
    }

    /** A new device's keys: none kept yet. */
    private val newDevice =
        object : UnlockKeys {
            override fun kept(): BackupKey? = null

            override fun keptPassphrase(): Passphrase? = null

            override fun passphraseKnown() = false

            override fun adopt(passphrase: Passphrase, key: BackupKey) = Unit
        }

    @Test
    fun `asking to turn sync on returns before the keyring is read`() {
        val shared = FakeAppData()
        // Another device started the library.
        joinLibrary(shared, kept = null, passphrase = passphrase, startWith = BackupKey.derive(passphrase))
        val drive = Counted(shared)
        val unlock = Unlock(drive, newDevice)

        unlock.request(passphrase)
        val readFirst = drive.reads
        unlock.join()

        assertEquals(0, readFirst)
        assertIs<Unlock.State.On>(unlock.state.value)
    }
}
