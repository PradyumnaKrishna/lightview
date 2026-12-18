// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import kotlin.test.Test
import kotlin.test.assertEquals

class ShortNamesTest {
    @Test
    fun `a first name others share takes its last name's initial, or the whole last name when those clash too`() {
        val names = listOf("Priya Sharma", "Priya Nair", "Priya", "Mom", "Tushar Mehta", "Rahul Verma", "Rahul Vohra")

        assertEquals(
            listOf("Priya S.", "Priya N.", "Priya", "Mom", "Tushar", "Rahul Verma", "Rahul Vohra"),
            names.map(shortNames(names + "Priya Sharma")::getValue),
        )
    }
}
