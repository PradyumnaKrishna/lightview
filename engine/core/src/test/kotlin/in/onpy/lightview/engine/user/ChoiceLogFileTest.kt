// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupCipher
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.BackupRefusal
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.testUser
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class ChoiceLogFileTest {
    private val a = Fingerprint("a".repeat(64))

    private fun install() =
        testUser().let { user ->
            user to
                UserData(user, TestCatalog().db, MutableClock()).also { it.syncMirror() }
        }

    @Test
    fun `a choices log moves to another phone encrypted, and merging it again adds nothing`() {
        val (_, phone) = install()
        phone.mark(setOf(a), Mark.Hidden, on = true)
        val album = phone.createAlbum(AlbumName.parse("Goa")!!)
        phone.addToAlbum(album, setOf(a))
        val key = BackupKey.derive(Passphrase.parse("123456789012345678901234567890")!!, logN = 4)
        val sealed =
            ByteArrayOutputStream()
                .also { out ->
                    BackupCipher.encrypting(out, key).use {
                        it.write(ChoiceLogFile.encode(phone.log()).toByteArray())
                    }
                }.toByteArray()
        assertFalse(sealed.decodeToString().contains(a.hex), "hidden items never leave in plain form")

        val (otherUser, other) = install()
        val opened =
            assertIs<BackupCipher.Opened.Open>(BackupCipher.open(sealed.inputStream(), cost = 4) { _, _ -> key })
        val ops =
            assertIs<ChoiceLogFile.Decoded.Valid>(
                ChoiceLogFile.decode(opened.stream.readBytes().decodeToString()),
            ).ops
        other.mergeLog(ops)
        assertEquals(phone.snapshot(), other.snapshot())

        val count = otherUser.userQueries.opCount().executeAsOne()
        assertEquals(UserData.MergeReport(0, 0, 0, matched = 0, waiting = 1), other.mergeLog(ops))
        assertEquals(count, otherUser.userQueries.opCount().executeAsOne())
    }

    @Test
    fun `a log from a newer version is refused, not half read`() {
        val text = """{"format": "lightview-choices", "version": 5, "readVersion": 5, "ops": []}"""

        assertIs<ChoiceLogFile.Decoded.Invalid>(ChoiceLogFile.decode(text))
    }

    @Test
    fun `a log of a version too old to read is refused as such, not as damaged`() {
        val text = """{"format": "lightview-choices", "version": 1, "readVersion": 1, "ops": []}"""

        assertEquals(
            ChoiceLogFile.Decoded.Invalid(BackupRefusal.MadeBefore050),
            ChoiceLogFile.decode(text),
        )
    }
}
