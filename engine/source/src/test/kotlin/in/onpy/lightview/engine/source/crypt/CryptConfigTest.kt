// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt

import kotlin.test.Test
import kotlin.test.assertEquals

class CryptConfigTest {
    private fun parse(password: String) =
        CryptConfig.parse(
            """
            [encrypted]
            type = crypt
            remote = drive:path
            password = $password
            """.trimIndent(),
        )

    @Test
    fun `a password that is not valid base64 is refused, not thrown`() {
        assertEquals(CryptConfig.Parsed.Invalid(CryptProblem.NoPassword), parse("not base64!!!"))
    }

    @Test
    fun `an obscured password shorter than its IV is refused, not thrown`() {
        assertEquals(CryptConfig.Parsed.Invalid(CryptProblem.NoPassword), parse("AAAA"))
    }
}
