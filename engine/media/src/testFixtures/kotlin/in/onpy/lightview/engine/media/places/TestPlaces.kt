// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.places

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/** The bundled table's format from [placeLine]s: their zones and areas, each once, then the places by column. */
fun placesTable(vararg lines: String): Places {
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
fun bengaluruAndGoa(): Places {
    val karnataka = "19" to "Karnataka"
    return placesTable(
        placeLine(10, "Bengaluru", 12.9719, 77.5937, population = 8_495_492, feature = "PPLA", region = karnataka),
        placeLine(11, "Yelahanka", 13.1007, 77.5963, population = 116_447, region = karnataka),
        placeLine(1, "Panaji", 15.4909, 73.8278, population = 114_405, feature = "PPLA"),
    )
}

/** A place for [placesTable], with its areas, in Goa unless told otherwise. */
fun placeLine(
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
