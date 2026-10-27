// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.places

import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

internal fun placesTable(vararg lines: String): Places {
    val bytes = ByteArrayOutputStream()
    GZIPOutputStream(bytes).use { it.write(lines.joinToString("\n").toByteArray()) }
    return Places.load(bytes.toByteArray().inputStream())
}

class PlacesTest {
    private val places =
        placesTable(
            "15.4909\t73.8278\tPanaji\tGoa\tIndia\tAsia/Kolkata",
            "15.2993\t74.1240\tPonda\tGoa\tIndia\tAsia/Kolkata",
            "-0.0010\t179.9990\tEdge East\t\tNowhere\tPacific/Fiji",
        )

    @Test
    fun `a position takes the nearest place, across cell borders`() {
        // Calangute beach: Panaji is 13 km away, Ponda over 30.
        assertEquals(Place("Panaji", "Goa", "India", ZoneId.of("Asia/Kolkata")), places.nearest(15.5440, 73.7553))
        // Across the antimeridian from the place's cell.
        assertEquals("Edge East", places.nearest(0.0005, -179.9995)?.city)
    }

    @Test
    fun `a position far from every place gets none`() {
        assertNull(places.nearest(10.0, 70.0)) // the Arabian Sea
    }
}
