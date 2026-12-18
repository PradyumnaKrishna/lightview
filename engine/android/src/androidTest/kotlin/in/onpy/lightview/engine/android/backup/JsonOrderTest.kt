// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import `in`.onpy.lightview.engine.backup.file.BackupFolder
import `in`.onpy.lightview.engine.backup.sync.giftJson
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals

/** Android's JSONObject keeps insertion order, so there the bytes written follow the order of the puts. */
@RunWith(AndroidJUnit4::class)
class JsonOrderTest {
    @Test
    fun aFolderAndAPassphraseGiftKeepTheirKeyOrder() {
        assertEquals(
            """{"source":"drive","crypt":true,"id":"1AbC","name":"Library"}""",
            BackupFolder("drive", crypt = true, id = "1AbC", name = "Library").toJson().toString(),
        )
        assertEquals(
            """{"passphraseKey":"AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMA==","passphrase":"K7M29QXAH4TB0WZ1R8CDNP3E"}""",
            giftJson(ByteArray(49) { it.toByte() }, "K7M29QXAH4TB0WZ1R8CDNP3E"),
        )
    }
}
