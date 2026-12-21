// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.places

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlacesTest {
    private val places =
        placesTable(
            placeLine(1, "Panaji", 15.4909, 73.8278, population = 114_405, feature = "PPLA"),
            placeLine(2, "Ponda", 15.2993, 74.1240),
            placeLine(3, "Edge East", -0.0010, 179.9990, country = "NW" to "Nowhere", zone = "Pacific/Fiji"),
        )

    @Test
    fun `a position takes the nearest place, across cell borders`() {
        // Calangute beach: Panaji is 13 km away, Ponda over 30.
        val place = places.nearest(15.5440, 73.7553)!!
        assertEquals("Panaji" to ZoneId.of("Asia/Kolkata"), place.name to place.timeZone)
        // Across the antimeridian from the place's cell.
        assertEquals("Edge East", places.nearest(0.0005, -179.9995)?.name)
    }

    @Test
    fun `a position at 70°N takes the nearer place a cell further east`() {
        val norway = "NO" to "Norway"
        val table =
            placesTable(
                placeLine(1, "West", 70.5, 19.85, country = norway, zone = "Europe/Oslo"),
                placeLine(2, "East", 70.5, 22.05, country = norway, zone = "Europe/Oslo"),
            )
        // A degree of longitude is 37 km here: West is 42 km away, East 39, two cells east.
        assertEquals("East", table.locate(70.5, 20.99).place?.name)
    }

    @Test
    fun `a place in the bundled table carries its district, region and country with their other names`() {
        val bundled = Places.load(File(System.getProperty("lightview.places")).inputStream())
        val madikeri = bundled.nearest(12.4244, 75.7382)!!

        assertEquals(
            listOf("Madikeri", "Kodagu", "Karnataka", "India", "Asia/Kolkata"),
            listOf(
                madikeri.name,
                madikeri.district?.name,
                madikeri.region?.name,
                madikeri.country?.name,
                madikeri.timeZone?.id,
            ),
        )
        assertTrue("Coorg" in madikeri.district!!.otherNames.split('|'))
    }

    @Test
    fun `the bundled table is the one Places VERSION names`() {
        val table = File(System.getProperty("lightview.places")).readBytes()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(table).joinToString("") { "%02x".format(it) }
        // A new table names photos differently: bump Places.VERSION, then pin the new table here.
        assertEquals(
            6L to "258d5763e5902b36954c24affd365cc2f9f8da80b970e71a21ef980ccef21a3c",
            Places.VERSION to sha256,
        )
    }

    @Test
    fun `a position far from every place gets none`() {
        assertNull(places.nearest(10.0, 70.0)) // the Arabian Sea
    }

    @Test
    fun `a city holds its suburbs inside its area and has a nearby ring beyond`() {
        val table =
            placesTable(
                placeLine(10, "Bengaluru", 12.9719, 77.5937, population = 8_495_492, feature = "PPLA"),
                placeLine(11, "Yelahanka", 13.1007, 77.5963, population = 116_447),
                placeLine(12, "Shivajinagar", 12.9800, 77.6000, population = 138_170, feature = "PPLX"),
            )
        // 14 km out, named after Yelahanka, inside Bengaluru's 26 km.
        assertEquals("Yelahanka", table.nearest(13.1000, 77.5960)?.name)
        assertEquals(
            listOf("Yelahanka" to true, "Bengaluru" to true),
            table.locate(13.1000, 77.5960).areas.map { it.city.name to it.inside },
        )
        // 40 km out: in Bengaluru's nearby ring only.
        assertEquals(
            listOf("Bengaluru" to false),
            table.locate(13.3317, 77.5937).areas.map { it.city.name to it.inside },
        )
        // A section of a city never has an area of its own.
        assertNull(Places.areaKm(138_170, "PPLX"))
    }

    @Test
    fun `a photo deep in a dense metro is inside the big city, however many towns' rings hold it`() {
        val towns =
            (1..12).map {
                placeLine(100L + it, "Town $it", 28.70 + it * 0.004, 77.10 + it * 0.004, population = 20_000)
            }
        val table =
            placesTable(
                placeLine(1273294, "Delhi", 28.6519, 77.2315, population = 11_034_555, feature = "PPLA"),
                *towns.toTypedArray(),
            )

        assertTrue(table.locate(28.73, 77.13).areas.any { it.city.name == "Delhi" && it.inside })
    }

    @Test
    fun `a place naming a zone the table doesn't list is a malformed table`() {
        val sections =
            listOf("@zones", "Asia/Kolkata", "@areas", "@id", "1", "@latitude", "0", "@longitude", "0") +
                listOf("@name", "X", "@feature", "PPL", "@population", "0", "@country", "IN") +
                listOf("@admin1", "", "@admin2", "", "@zone", "1", "@others", "")
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(sections.joinToString("") { "$it\n" }.toByteArray()) }

        assertFailsWith<IllegalStateException> { Places.load(bytes.toByteArray().inputStream()) }
    }

    @Test
    fun `readers sharing the table load it once`() {
        var loads = 0
        val table =
            PlaceTable {
                loads++
                places
            }

        table()
        table()

        assertEquals(1, loads)
    }
}
