// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.data.choices.folder
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptProblem
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class CryptConfigsTest {
    private val folders = PipelineHarness().choices.folders
    private val secrets = Memory()
    private val configs = CryptConfigs(folders, secrets)

    private fun conf(case: String) = File(System.getProperty("lightview.crypt"), "$case/rclone.conf").readText()

    private fun CryptConfigs.imported(text: String) = assertIs<CryptImport.Remotes>(import(text)).remotes

    private fun FolderChoices.encrypted(root: String, crypt: String?, check: String?) =
        addFolder("drive-crypt", root, root, FolderAccess(null, crypt, check))

    @Test
    fun `importing the same config again keeps the one stored, beside others`() {
        val first = configs.imported(conf("standard")).single()
        val other = configs.imported(conf("off")).single()

        assertEquals(first, configs.imported(conf("standard")).single())
        assertEquals(first, CryptConfigs(folders, secrets).remote(first.key))
        assertEquals(other, CryptConfigs(folders, secrets).remote(other.key))
    }

    @Test
    fun `a file without a crypt remote is refused`() {
        assertEquals(CryptImport.Unusable(CryptProblem.NoCryptRemote), configs.import("[gdrive]\ntype = drive\n"))
    }

    @Test
    fun `a folder another device added opens with any config here that fits its check`() {
        configs.imported(conf("off"))
        val fits = configs.imported(conf("standard")).single().key
        folders.encrypted("c", crypt = "f".repeat(64), check = configs.checkOf(fits, "c"))

        assertEquals(fits, configs.keyFor(folders.folder("drive:c")!!))
    }

    @Test
    fun `the one config from before they were kept apart goes to the folders shown here`() {
        secrets.text = assertIs<CryptConfig.Parsed.Valid>(CryptConfig.parse(conf("standard"))).section
        folders.encrypted("c", crypt = null, check = null)

        configs.adoptOlder()

        assertEquals(configs.imported(conf("standard")).single().key, folders.folder("drive:c")?.crypt)
    }

    @Test
    fun `a config goes once no library folder opens with it`() {
        val key = configs.imported(conf("standard")).single().key
        val unused = configs.imported(conf("off")).single().key
        folders.encrypted("c", key, configs.checkOf(key, "c"))

        configs.forgetUnused()
        assertEquals(key, configs.remote(key)?.key)
        assertNull(configs.remote(unused))

        folders.removeFolder("drive:c", fromLibrary = true)
        configs.forgetUnused()
        assertNull(secrets.text)
    }

    private class Memory(var text: String? = null) : SecretStore {
        override fun save(text: String) {
            this.text = text
        }

        override fun load() = text

        override fun delete() {
            text = null
        }
    }
}
