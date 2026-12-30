// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CameraNamesTest {
    @Test
    fun `one maker is one name, however its photos write it`() {
        assertEquals(setOf("Sony"), listOf("SONY", "Sony", " sony ").map { makerOf(it) }.toSet())
        assertEquals("Nikon", makerOf("NIKON CORPORATION"))
        assertEquals("Casio", makerOf("CASIO COMPUTER CO.,LTD."))
        assertEquals("OnePlus", makerOf("OnePlus"))
        assertEquals("LG", makerOf("LG Electronics"))
        assertEquals("Kodak", makerOf("EASTMAN KODAK COMPANY"))
        assertNull(makerOf("  "))
        assertNull(makerOf(null))
    }

    @Test
    fun `a model is said without its maker`() {
        assertEquals("EOS 80D", modelOf("Canon", "Canon EOS 80D"))
        assertEquals("D750", modelOf("NIKON CORPORATION", "NIKON D750"))
        assertEquals("SM-G973F", modelOf("samsung", "SM-G973F"))
        assertEquals("Nokia6.1", modelOf("Nokia", "Nokia6.1"))
        assertEquals("DV 5900", modelOf(null, "DV 5900"))
        assertNull(modelOf("Canon", null))
    }
}
