// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.file

import `in`.onpy.lightview.engine.MemorySecret
import `in`.onpy.lightview.engine.MemoryUnlockedSecret
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.backup.keys.BackupKey
import `in`.onpy.lightview.engine.backup.keys.BackupKeys
import `in`.onpy.lightview.engine.backup.keys.Passphrase
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupFileTest {
    private val passphrase = Passphrase.random()
    private val key = BackupKey.derive(passphrase)
    private val check = "0123456789abcdef".repeat(2)

    private fun keys(kept: BackupKey? = null, of: Passphrase = passphrase) =
        BackupKeys(MemorySecret(), MemoryUnlockedSecret()).also { keys -> kept?.let { keys.adopt(of, it) } }

    private fun PipelineHarness.backupFile(keys: BackupKeys) = BackupFile(keys, backupWriter(), backupMerger(), {}, {})

    private fun write(keys: BackupKeys, encrypt: Boolean = true): ByteArray? {
        val phone = PipelineHarness()
        phone.choices.folders.addFolder("drive-crypt", "root", "Library", FolderAccess(null, null, check))
        val writing = phone.backupFile(keys).writing(encrypt) ?: return null
        val out = ByteArrayOutputStream()
        writing.write(out, BackupLevel.Data, "test", "test") { _, _ -> }
        return out.toByteArray()
    }

    private fun encrypted() = write(keys(key))!!

    @Test
    fun `an encrypted backup restores on another phone only with its passphrase, bringing its key and crypt checks`() {
        val file = encrypted()
        val keys = keys()
        val phone = PipelineHarness()
        val backup = phone.backupFile(keys)

        assertTrue(BackupCipher.isEncrypted(file))
        assertEquals(BackupFile.Refused.WrongPassphrase, backup.restore(file.inputStream(), Passphrase.random()))
        assertNull(keys.kept())
        assertIs<BackupFile.Restored.Merged>(backup.restore(file.inputStream(), passphrase))
        assertTrue(keys.kept()!!.sameAs(key))
        val folders = phone.choices.folders.folded()
        assertEquals(check, folders.byName.single().cryptCheck)
    }

    @Test
    fun `a backup is encrypted only when asked, and only under a kept key`() {
        assertNull(write(keys(), encrypt = true))
        assertFalse(BackupCipher.isEncrypted(write(keys(key), encrypt = false)!!))
    }

    @Test
    fun `restoring a backup made under another passphrase keeps this phone's key`() {
        val other = Passphrase.random()
        val file = write(keys(BackupKey.derive(other), of = other))!!
        val keys = keys(key)

        assertIs<BackupFile.Restored.Merged>(PipelineHarness().backupFile(keys).restore(file.inputStream(), other))
        assertTrue(keys.kept()!!.sameAs(key))
    }

    @Test
    fun `a damaged encrypted backup is refused as damaged`() {
        val phone = PipelineHarness().backupFile(keys(key))
        val damaged = encrypted().copyOf(20).inputStream()

        assertEquals(BackupFile.Refused.Invalid(BackupRefusal.Damaged), phone.inspect(damaged, null))
    }
}
