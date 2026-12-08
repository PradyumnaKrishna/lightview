// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.places

import java.io.InputStream
import java.time.ZoneId
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A country, region or district: its [code], then its name, when the table has one, and its other
 * names, '|'-separated.
 */
class Area(val code: AreaCode, val name: String?, val otherNames: String)

/**
 * A populated place, in its district, region and country.
 *
 * @property areaKm the radius of its area when it is a city a photo can lie inside; null for a
 *   locality, found only by the photos named after it
 * @property otherNames Latin-script alternate names, '|'-separated ("Bangalore" for Bengaluru)
 */
data class Place(
    val id: String,
    val name: String,
    val country: Area?,
    val region: Area?,
    val district: Area?,
    val timeZone: ZoneId?,
    val population: Long,
    val areaKm: Double?,
    val otherNames: String,
) {
    val nearbyKm: Double? get() = areaKm?.let { it + it.coerceIn(NEARBY_MIN_KM, NEARBY_MAX_KM) }

    val level: PlaceLevel get() = if (areaKm != null) PlaceLevel.City else PlaceLevel.Locality

    /** The area it lies in, as far as the table says: its district, else its region or country. */
    val area: AreaCode? get() = (district ?: region ?: country)?.code
}

private const val NEARBY_MIN_KM = 5.0
private const val NEARBY_MAX_KM = 25.0
private const val MIN_AREA_KM = 2.0
private const val MAX_AREA_KM = 30.0

/** A city whose area or nearby ring holds a position. */
data class InArea(val city: Place, val inside: Boolean, val km: Double)

/**
 * Where a position is: [place], the nearest place, which it is named after; [areas], the cities
 * whose area holds it (all of them: a photo named after a suburb is found by the city around it
 * this way), then those whose nearby ring does, nearest first, at most [Places.AREAS_PER_PHOTO]. In
 * a dense metro many towns' rings hold a photo nearer than the big city's centre, which must not
 * crowd the city out.
 */
class Located(val place: Place?, val areas: List<InArea>)

/**
 * From the GeoNames table (CC BY 4.0, www.geonames.org). Taking the nearest town's zone, as ExifTool
 * does, is wrong only near zone borders. Places sit in 1° cells and a lookup searches the cells its
 * reach touches; all ~170,000 with their codes and other names take tens of MB, so load for a naming
 * pass and drop.
 */
class Places private constructor(
    private val latitudes: FloatArray,
    private val longitudes: FloatArray,
    private val places: Array<Place>,
    private val cells: Map<Int, IntArray>,
) {
    fun zoneAt(latitude: Double, longitude: Double): ZoneId? = nearest(latitude, longitude)?.timeZone

    fun nearest(latitude: Double, longitude: Double): Place? {
        var best = -1
        var bestKm = MAX_DISTANCE_KM
        around(latitude, longitude, MAX_DISTANCE_KM) { i, km ->
            if (km < bestKm) {
                bestKm = km
                best = i
            }
        }
        return if (best < 0) null else places[best]
    }

    fun locate(latitude: Double, longitude: Double): Located {
        var best = -1
        var bestKm = MAX_DISTANCE_KM
        val found = ArrayList<InArea>()
        around(latitude, longitude, REACH_KM) { i, km ->
            if (km < bestKm) {
                bestKm = km
                best = i
            }
            val city = places[i]
            val area = city.areaKm ?: return@around
            if (km <= city.nearbyKm!!) found += InArea(city, km <= area, km)
        }
        val (inside, near) = found.sortedBy { it.km }.partition { it.inside }
        return Located(if (best < 0) null else places[best], inside + near.take(AREAS_PER_PHOTO))
    }

    fun all(): List<Place> = places.asList()

    /**
     * Every place within [reachKm] of the position, with its distance, and maybe a few just past it.
     * A degree of longitude narrows towards the poles, so the cells searched east and west widen
     * with the latitude. The haversine runs only on places a flat distance doesn't already put past
     * the reach; it takes a degree of longitude as at the reach's poleward edge, the shortest, so it
     * never puts a place too far.
     */
    private inline fun around(latitude: Double, longitude: Double, reachKm: Double, each: (Int, Double) -> Unit) {
        val reach = reachKm * SLACK / KM_PER_DEGREE
        val shrink = cos(Math.toRadians(minOf(90.0, abs(latitude) + reach)))
        val east = if (reach >= 180 * shrink) 180.0 else reach / shrink
        val west = floor(longitude - east).toInt()
        val columns = if (east >= 180) -180..179 else west..floor(longitude + east).toInt()
        for (row in floor(latitude - reach).toInt()..floor(latitude + reach).toInt()) {
            for (column in columns) {
                val candidates = cells[cell(row, Math.floorMod(column + 180, 360) - 180)] ?: continue
                for (i in candidates) {
                    val dLat = latitudes[i] - latitude
                    var dLon = abs(longitudes[i] - longitude)
                    if (dLon > 180) dLon = 360 - dLon
                    if (dLat * dLat + dLon * dLon * shrink * shrink > reach * reach) continue
                    each(i, distanceKm(latitude, longitude, latitudes[i].toDouble(), longitudes[i].toDouble()))
                }
            }
        }
    }

    companion object {
        /**
         * Version of the bundled table and of how photos are placed in it; bump it whenever
         * `places.tsv.gzip` is rebuilt or the areas change, so every photo is named again from kept
         * metadata.
         */
        const val VERSION = 5L

        const val MAX_DISTANCE_KM = 50.0

        /** Rings a photo is recorded near; the areas it is inside are all recorded. */
        const val AREAS_PER_PHOTO = 8

        /** A city has an area from this many people, or when it is a regional or national seat. */
        const val CITY_POPULATION = 15_000

        /**
         * People per km² of a city's built-up area, which sizes its circle: Bengaluru (8.5 M) 26 km,
         * Paris (2.1 M, the city alone) 13 km. A starting value, to calibrate against published
         * urban areas.
         */
        const val URBAN_DENSITY = 4_000.0

        private val SEATS = setOf("PPLA", "PPLA2", "PPLA3", "PPLA4", "PPLC")

        /** The radius of a city's area, or null for a place too small to have one. */
        fun areaKm(population: Long, feature: String): Double? {
            // PPLX is a section of a city (a Paris arrondissement): found inside its city instead.
            if (feature == "PPLX" || (population < CITY_POPULATION && feature !in SEATS)) return null
            return sqrt(population / (PI * URBAN_DENSITY)).coerceIn(MIN_AREA_KM, MAX_AREA_KM)
        }

        /**
         * Reads the table `tools/geonames/build.sh` writes: its zones, its areas (countries, regions
         * and districts by code), then the places, which refer to both. A zone this device's
         * time-zone database does not know is dropped.
         *
         * @throws IllegalStateException on a malformed line: the table is bundled, so that is a bug,
         *   which must not leave every photo without a place
         */
        fun load(gzipped: InputStream): Places {
            val latitudes = ArrayList<Float>()
            val longitudes = ArrayList<Float>()
            val places = ArrayList<Place>()
            val known = ZoneId.getAvailableZoneIds()
            val zones = ArrayList<ZoneId?>()
            // Shared by every place in them.
            val areas = HashMap<String, Area>()

            fun area(code: AreaCode) = areas.getOrPut(code.id) { Area(code, null, "") }
            var section = ""
            GZIPInputStream(gzipped).bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.startsWith('@')) {
                        section = line.substringBefore(' ')
                        continue
                    }
                    val f = line.split('\t')
                    when (section) {
                        "@zones" -> {
                            zones += line.takeIf { it in known }?.let(ZoneId::of)
                        }

                        "@areas" -> {
                            check(f.size == 3) { "Malformed area: $line" }
                            areas[f[0]] = Area(AreaCode(f[0]), f[1].ifEmpty { null }, f[2])
                        }

                        "@places" -> {
                            check(f.size == 11 && f[3].isNotEmpty()) { "Malformed place: $line" }
                            val (id, latitude, longitude, name, feature) = f
                            val population = f[5].toLong()
                            val (countryCode, admin1, admin2) = f.subList(6, 9)
                            val country = countryCode.ifEmpty { null }?.let { area(AreaCode(it)) }
                            val region =
                                country?.takeIf { admin1.isNotEmpty() }?.let { area(AreaCode.of(countryCode, admin1)) }
                            val district =
                                region
                                    ?.takeIf { admin2.isNotEmpty() }
                                    ?.let { area(AreaCode.of(countryCode, admin1, admin2)) }
                            latitudes += latitude.toFloat()
                            longitudes += longitude.toFloat()
                            places +=
                                Place(
                                    id = id,
                                    name = name,
                                    country = country,
                                    region = region,
                                    district = district,
                                    timeZone = zones[f[9].toInt()],
                                    population = population,
                                    areaKm = areaKm(population, feature),
                                    otherNames = f[10],
                                )
                        }

                        else -> {
                            error("A line outside the table's sections: $line")
                        }
                    }
                }
            }
            val cells =
                places.indices
                    .groupBy { cell(floor(latitudes[it].toDouble()).toInt(), floor(longitudes[it].toDouble()).toInt()) }
                    .mapValues { it.value.toIntArray() }
            return Places(latitudes.toFloatArray(), longitudes.toFloatArray(), places.toTypedArray(), cells)
        }

        /** As far as a photo can be from a place it is named after or a city whose ring holds it. */
        private const val REACH_KM = MAX_AREA_KM + NEARBY_MAX_KM

        private const val KM_PER_DEGREE = 6371.0 * PI / 180

        /** Room for the flat distance's error, far under 1% at this reach. */
        private const val SLACK = 1.01

        // Longitude 180 is -180: one column, not the next row's first.
        private fun cell(row: Int, column: Int) = row * 360 + if (column >= 180) column - 360 else column

        private fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
            return 2 * 6371.0 * asin(sqrt(a))
        }
    }
}
