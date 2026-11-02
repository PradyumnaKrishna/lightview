// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RcloneConfigCheckTest {
    private fun config(scope: String?) =
        """
        [gdrive]
        type = drive
        client_id = id
        ${scope?.let { "scope = $it" } ?: ""}
        token = {"access_token":"x"}

        [gcrypt]
        type = crypt
        remote = gdrive:Photos
        password = obscured
        password2 = obscured
        """.trimIndent()

    @Test
    fun `a crypt remote over read-only Drive is usable`() {
        assertEquals(
            RcloneConfigCheck.Result.Valid(listOf("gcrypt")),
            RcloneConfigCheck.check(config("drive.readonly")),
        )
    }

    // Light View never writes, and the credentials it holds must not be able to either.
    @Test
    fun `Drive credentials that can write are refused`() {
        for (scope in listOf(null, "drive", "drive.file")) {
            val result = assertIs<RcloneConfigCheck.Result.Invalid>(RcloneConfigCheck.check(config(scope)))
            assertTrue("can write" in result.reason, result.reason)
        }
    }

    @Test
    fun `a Drive remote without its own client ID and secret is reported`() {
        val text =
            """
            [mine]
            type = drive
            scope = drive.readonly
            client_id = 123.apps.googleusercontent.com
            client_secret = abc

            [halfway]
            type = drive
            scope = drive.readonly
            client_id = 456.apps.googleusercontent.com

            [shared]
            type = drive
            scope = drive.readonly
            """.trimIndent()

        assertEquals(listOf("halfway", "shared"), RcloneConfigCheck.remotesWithoutOwnClient(text))
    }

    @Test
    fun `a password-protected config is refused with what to do instead`() {
        val result =
            RcloneConfigCheck.check("# Encrypted rclone configuration File\n\nRCLONE_ENCRYPT_V0:\nabc")

        assertTrue("unencrypted copy" in assertIs<RcloneConfigCheck.Result.Invalid>(result).reason)
    }
}
