// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@RunWith(AndroidJUnit4::class)
class RcloneConfigStoreTest {
    // The config holds the Drive token and the crypt password and salt.
    @Test
    fun theConfigComesBackWhileTheFileNeverHoldsItReadably() {
        val file =
            File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "test-rclone.conf.enc")
        val store = RcloneConfigStore(file)
        val config = "[gcrypt]\ntype = crypt\npassword = secret-password\n"

        store.save(config)

        assertEquals(config, store.load())
        assertFalse("secret-password" in file.readBytes().decodeToString())
        store.delete()
    }
}
