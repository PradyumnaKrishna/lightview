// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt
import `in`.onpy.lightview.engine.source.LocalFolderSource
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ConfigCheckTest {
    private val off = File(javaClass.getResource("/crypt/off")!!.toURI())
    private val standard = File(javaClass.getResource("/crypt/standard")!!.toURI())

    private fun config(text: String) = assertIs<CryptConfig.Parsed.Valid>(CryptConfig.parse(text)).config

    @Test
    fun `the remote's own config opens it, one with other passwords is refused even when names decode`() {
        val text = off.resolve("rclone.conf").readText()
        val otherPassword =
            text.replace(
                Regex("(?m)^password = .*$"),
                standard.resolve("rclone.conf").readLines().first {
                    it.startsWith("password = ")
                },
            )
        val cipher = LocalFolderSource(off.resolve("cipher").toPath())

        assertEquals(ConfigCheck.Opens, ConfigCheck.of(config(text), cipher))
        assertEquals(ConfigCheck.DoesNotOpen, ConfigCheck.of(config(otherPassword), cipher))
    }
}
