// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.file
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
        assertNull(Passphrase.parse("12345 67890 12345 67890 12345 67890"))
        assertNull(Passphrase.parse(shown.text.dropLast(1)))
        assertNull(Passphrase.parse(shown.text.dropLast(1) + "U"))
    }

    @Test
    fun `only a strong passphrase of the current form is set anew, and every new one is`() {
        val weak =
            listOf(
                "000000000000000000000000",
                "0123456789ABCDEFGHJKMNPQ",
                "K7M2K7M2K7M2K7M2K7M2K7M2",
            ).map { Passphrase.parse(it)!! }

        assertTrue(weak.none { it.isStrong() })
        assertTrue(Passphrase.parse("K7M29QXAH4TB0WZ1R8CDNP3E")!!.isStrong())
        assertTrue(List(1_000) { Passphrase.random() }.all { it.isStrong() })
    }
}
