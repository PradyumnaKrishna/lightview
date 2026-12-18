// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.android.engine
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@RunWith(AndroidJUnit4::class)
class KeystoreSecretStoreTest {
    @Test
    fun theSecretComesBackWhileTheFileNeverHoldsItReadably() {
        val file =
            File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "test-secret.enc")
        val store = KeystoreSecretStore(file)
        val config = "[gcrypt]\ntype = crypt\npassword = secret-password\n"

        store.save(config)

        assertEquals(config, store.load())
        assertFalse("secret-password" in file.readBytes().decodeToString())
        store.delete()
    }
}
