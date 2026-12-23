// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.common.UnlockedSecretStore.Read
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class KeystoreSecretStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun tempDir(name: String): File = File(context.cacheDir, "$name-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun theSecretComesBackWhileTheFileNeverHoldsItReadably() {
        val file = File(context.noBackupFilesDir, "test-secret.enc")
        val store = KeystoreSecretStore(file)
        val config = "[gcrypt]\ntype = crypt\npassword = secret-password\n"

        store.save(config)

        assertEquals(config, store.load())
        assertFalse("secret-password" in file.readBytes().decodeToString())
        store.delete()
    }

    @Test
    fun loadNeverGeneratesAKeyAndHandlesTruncatedOrUnavailableKeystore() {
        val dir = tempDir("load-guards")
        val file = File(dir, "backup.key.enc")
        val emptyKeys = FakeKeyring()
        val store = KeystoreSecretStore(file, emptyKeys)

        file.writeBytes(ByteArray(28) { 7 })
        assertNull(store.load())
        assertEquals(0, emptyKeys.generated)

        val validStore = KeystoreSecretStore(file, FakeKeyring(newAesKey()))
        file.writeBytes(ByteArray(12) { 7 })
        assertNull(validStore.load())

        val throwingStore = KeystoreSecretStore(file, ThrowingKeyring())
        file.writeBytes(ByteArray(28) { 7 })
        assertNull(throwingStore.load())
        assertTrue(file.exists())
        dir.deleteRecursively()
    }

    @Test
    fun saveGuardsAliasKeyGenerationAndReplacesAtomically() {
        val dir = tempDir("save-guards")
        val sibling = File(dir, "backup.key.enc").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val sharedKeys = FakeKeyring()
        val shared = KeystoreSecretStore(File(dir, "sync.key.enc"), sharedKeys)

        assertFailsWith<IllegalStateException> { shared.save("new") }
        assertEquals(0, sharedKeys.generated)

        // Unlocked store uses its own alias, so sibling shared secrets do not block it; its own file does.
        val unlockedFile = File(dir, SealedFiles.UNLOCKED_FILE)
        val unlockedKeys = FakeKeyring()
        val unlocked = KeystoreUnlockedSecretStore(context, unlockedFile, unlockedKeys)
        assertTrue(unlocked.save("first"))
        assertEquals(Read.Value("first"), unlocked.load())
        assertTrue(unlocked.save("second"))
        assertEquals(Read.Value("second"), unlocked.load())
        assertFalse(File(dir, "${unlockedFile.name}.tmp").exists())

        unlockedKeys.forget()
        assertFailsWith<IllegalStateException> { unlocked.save("third") }
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(sibling.readBytes()))
        dir.deleteRecursively()
    }
}

private class FakeKeyring(private var key: SecretKey? = null) : SecretKeyring {
    var generated = 0

    override fun existing(): SecretKey? = key

    override fun generate(): SecretKey {
        generated++
        return newAesKey().also { key = it }
    }

    override fun forget() {
        key = null
    }
}

private class ThrowingKeyring : SecretKeyring {
    override fun existing(): SecretKey? = throw ProviderException("Keystore is unavailable")

    override fun generate(): SecretKey = error("must not generate")

    override fun forget() = Unit
}

private fun newAesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
