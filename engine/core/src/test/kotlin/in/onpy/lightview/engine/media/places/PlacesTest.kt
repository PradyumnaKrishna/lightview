// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.places

import app.cash.sqldelight.db.QueryResult
import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.library.details.PlaceProcessor
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.readDetails
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bundled table's format from [placeLine]s: their zones and areas, each once, then the places by column. */
internal fun placesTable(vararg lines: String): Places {
    val records = lines.flatMap { it.lines() }.map { it.substringBefore('\t') to it.substringAfter('\t') }
    val places = records.filter { it.first == "@places" }.map { it.second.split('\t') }
    val zones = places.map { it[9] }.distinct()
    val latitudes = places.map { Math.round(it[1].toDouble() * 10_000) }
    val columns =
        listOf(
            "id",
            "latitude",
            "longitude",
            "name",
            "feature",
            "population",
            "country",
            "admin1",
            "admin2",
            "zone",
            "others",
        ).flatMapIndexed { c, name ->
            listOf("@$name") +
                places.mapIndexed { i, row ->
                    when (c) {
                        1 -> latitudes[i] - (latitudes.getOrNull(i - 1) ?: 0)
                        2 -> Math.round(row[2].toDouble() * 10_000)
                        9 -> zones.indexOf(row[9])
                        else -> row[c]
                    }.toString()
                }
        }
    val table =
        listOf("@zones") + zones + "@areas" + records.filter { it.first == "@areas" }.map { it.second }.distinct() +
            columns
    val bytes = ByteArrayOutputStream()
    GZIPOutputStream(bytes).use { it.write(table.joinToString("") { line -> "$line\n" }.toByteArray()) }
    return Places.load(bytes.toByteArray().inputStream())
}

/** Bengaluru with Yelahanka inside it, in Karnataka, and Panaji in Goa. */
internal fun bengaluruAndGoa(): Places {
    val karnataka = "19" to "Karnataka"
    return placesTable(
        placeLine(10, "Bengaluru", 12.9719, 77.5937, population = 8_495_492, feature = "PPLA", region = karnataka),
        placeLine(11, "Yelahanka", 13.1007, 77.5963, population = 116_447, region = karnataka),
        placeLine(1, "Panaji", 15.4909, 73.8278, population = 114_405, feature = "PPLA"),
    )
}

/** A place for [placesTable], with its areas, in Goa unless told otherwise. */
internal fun placeLine(
    id: Long,
    name: String,
    latitude: Double,
    longitude: Double,
    population: Long = 5_000,
    feature: String = "PPL",
    country: Pair<String, String> = "IN" to "India",
    region: Pair<String, String> = "33" to "Goa",
    district: Pair<String, String> = "627" to "North Goa",
    zone: String = "Asia/Kolkata",
    otherNames: String = "",
) = listOf(
    "@areas\t${country.first}\t${country.second}\t",
    "@areas\t${country.first}.${region.first}\t${region.second}\t",
    "@areas\t${country.first}.${region.first}.${district.first}\t${district.second}\t",
    listOf(
        "@places",
        id,
        latitude,
        longitude,
        name,
        feature,
        population,
        country.first,
        region.first,
        district.first,
        zone,
        otherNames,
    ).joinToString("\t"),
).joinToString("\n")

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
    fun `a photo losing its position loses its place rows`() =
        runTest {
            val catalog = TestCatalog()
            val source = FakeMediaSource()
            source.put("beach.jpg", testJpeg("2025:07:14 18:32:10"))
            Scanner(catalog.db).scan(catalog.sourceId, source)
            readDetails(catalog, source, user = catalog.userData())
            val processor = PlaceProcessor(catalog.db, { places })

            fun rows() =
                listOf("asset_place", "asset_area", "place").sumOf { table ->
                    catalog.driver
                        .executeQuery(null, "SELECT count(*) FROM $table", { c ->
                            c.next()
                            QueryResult.Value(c.getLong(0)!!)
                        }, 0)
                        .value
                }
            catalog.driver.execute(null, "UPDATE asset_metadata SET latitude = 15.544, longitude = 73.755", 0)
            processor.process()
            assertNotEquals(0, rows())

            catalog.driver.execute(null, "UPDATE asset_metadata SET latitude = NULL, longitude = NULL", 0)
            processor.process()
            assertEquals(0, rows())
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
