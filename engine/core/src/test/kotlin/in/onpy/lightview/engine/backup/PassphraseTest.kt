// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PassphraseTest {
    @Test
    fun `a passphrase reads the same however it is typed, and nothing else passes`() {
        val shown = Passphrase.random()
        val typed =
            shown.text
                .lowercase()
                .chunked(4)
                .joinToString("-")
                .replace('0', 'o')
                .replace('1', 'l')

        assertEquals(shown, Passphrase.parse(typed))
        assertNotNull(
            Passphrase.parse("12345 67890 12345 67890 12345 67890"),
            "a 30-digit passphrase from before letters",
        )
        assertNull(Passphrase.parse(shown.text.dropLast(1)))
        assertNull(Passphrase.parse(shown.text.dropLast(1) + "U"))
    }
}
