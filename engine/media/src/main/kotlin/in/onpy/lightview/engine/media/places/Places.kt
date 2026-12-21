// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.places
import java.io.InputStream
import java.lang.ref.SoftReference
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

/** A country's, region's or district's place row ID: its GeoNames codes joined, "IN", "IN.19" or "IN.19.572". */
@JvmInline
value class AreaCode(val id: String) {
    val country: String get() = id.substringBefore('.')

    val admin1: String? get() = codes.getOrNull(1)

    val admin2: String? get() = codes.getOrNull(2)

    /** The region it is or lies in; null for a country. */
    val region: AreaCode? get() = admin1?.let { of(country, it) }

    private val codes get() = id.split('.')

    companion object {
        fun of(country: String, admin1: String? = null, admin2: String? = null): AreaCode =
            AreaCode(listOfNotNull(country, admin1, admin2?.takeIf { admin1 != null }).joinToString("."))
    }
}

/**
 * The catalog's levels of place, smallest first: a city before the district or region of its name.
 * [stored] is as the catalog's `place.level` holds it.
 */
enum class PlaceLevel(val stored: String) {
    City("city"),
    Locality("locality"),
    District("district"),
    Region("region"),
    Country("country"),
    ;

    companion object {
        fun of(stored: String): PlaceLevel = entries.first { it.stored == stored }
    }
}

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

/** Where the place table comes from: the platform bundles it. */
fun interface PlaceSource {
    fun load(): Places
}

/**
 * The table every reader shares: loading it takes seconds on a phone and tens of MB, so it is
 * loaded once for all of them, and again only after memory was short.
 */
class PlaceTable(private val source: PlaceSource) : () -> Places {
    private var kept = SoftReference<Places>(null)

    @Synchronized
    override fun invoke(): Places = kept.get() ?: source.load().also { kept = SoftReference(it) }
}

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
    /** The places of cell k are `members[starts[k] until starts[k + 1]]`. */
    private val starts: IntArray,
    private val members: IntArray,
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
        for (row in maxOf(-90, floor(latitude - reach).toInt())..minOf(90, floor(latitude + reach).toInt())) {
            for (column in columns) {
                val k = cell(row, Math.floorMod(column + 180, 360) - 180)
                for (j in starts[k] until starts[k + 1]) {
                    val i = members[j]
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
        const val VERSION = 6L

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
         * and districts by code), then the places a column at a time, which refer to both. A zone this
         * device's time-zone database does not know is dropped.
         *
         * @throws IllegalStateException on a malformed table: it is bundled, so that is a bug, which
         *   must not leave every photo without a place
         */
        fun load(gzipped: InputStream): Places {
            val known = ZoneId.getAvailableZoneIds()
            val zones = ArrayList<ZoneId?>()
            val areas = HashMap<String, Area>()
            val ids = ArrayList<String>()
            var columns: Columns? = null
            var section = ""
            var row = 0
            GZIPInputStream(gzipped).bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.startsWith('@')) {
                        columns?.ended(section, row)
                        section = line.substringBefore(' ')
                        row = 0
                        continue
                    }
                    when (section) {
                        "@zones" -> {
                            zones += line.takeIf { it in known }?.let(ZoneId::of)
                        }

                        "@areas" -> {
                            val f = line.split('\t')
                            check(f.size == 3) { "Malformed area: $line" }
                            areas[f[0]] = Area(AreaCode(f[0]), f[1].ifEmpty { null }, f[2])
                        }

                        "@id" -> {
                            ids += line
                        }

                        else -> {
                            val c = columns ?: Columns(ids.size).also { columns = it }
                            check(row < ids.size) { "$section has more lines than @id" }
                            c.read(section, row++, line)
                        }
                    }
                }
            }
            val c = checkNotNull(columns) { "No places" }
            c.ended(section, row)
            check(c.complete()) { "A place column is short" }

            fun area(code: AreaCode) = areas.getOrPut(code.id) { Area(code, null, "") }
            val places =
                Array(ids.size) { i ->
                    val name = checkNotNull(c.names[i]?.ifEmpty { null }) { "A place without a name: ${ids[i]}" }
                    val countryCode = c.countries[i]!!
                    val admin1 = c.admin1s[i]!!
                    val country = countryCode.ifEmpty { null }?.let { area(AreaCode(it)) }
                    val region =
                        country?.takeIf { admin1.isNotEmpty() }?.let { area(AreaCode.of(countryCode, admin1)) }
                    val district =
                        region
                            ?.takeIf { c.admin2s[i]!!.isNotEmpty() }
                            ?.let { area(AreaCode.of(countryCode, admin1, c.admin2s[i])) }
                    Place(
                        id = ids[i],
                        name = name,
                        country = country,
                        region = region,
                        district = district,
                        timeZone = zones.getOrElse(c.zones[i]) { error("${ids[i]} names no zone of @zones") },
                        population = c.populations[i],
                        areaKm = areaKm(c.populations[i], c.features[i]!!),
                        otherNames = c.others[i]!!,
                    )
                }
            val cellOf =
                IntArray(places.size) {
                    cell(floor(c.latitudes[it].toDouble()).toInt(), floor(c.longitudes[it].toDouble()).toInt())
                }
            val starts = IntArray(CELLS + 1)
            for (k in cellOf) starts[k + 1]++
            for (k in 1..CELLS) starts[k] += starts[k - 1]
            val filled = starts.copyOf(CELLS)
            val members = IntArray(places.size)
            for (i in cellOf.indices) members[filled[cellOf[i]]++] = i
            return Places(c.latitudes, c.longitudes, places, starts, members)
        }

        /** As far as a photo can be from a place it is named after or a city whose ring holds it. */
        private const val REACH_KM = MAX_AREA_KM + NEARBY_MAX_KM

        private const val KM_PER_DEGREE = 6371.0 * PI / 180

        /** Room for the flat distance's error, far under 1% at this reach. */
        private const val SLACK = 1.01

        // Latitudes -90 to 90 by longitudes -180 to 179: 90°N is a row of its own.
        private const val CELLS = 181 * 360

        // Longitude 180 is -180: one column, not the next row's first.
        private fun cell(row: Int, column: Int) = (row + 90) * 360 + (if (column >= 180) column - 360 else column) + 180

        private fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
            return 2 * 6371.0 * asin(sqrt(a))
        }
    }
}

/**
 * The places' columns after `@id`, read straight into arrays: holding ~170,000 lines of each as
 * strings would take tens of MB more while the table loads. Codes repeat, so they share one string.
 */
private class Columns(size: Int) {
    val latitudes = FloatArray(size)
    val longitudes = FloatArray(size)
    val names = arrayOfNulls<String>(size)
    val features = arrayOfNulls<String>(size)
    val populations = LongArray(size)
    val countries = arrayOfNulls<String>(size)
    val admin1s = arrayOfNulls<String>(size)
    val admin2s = arrayOfNulls<String>(size)
    val zones = IntArray(size)
    val others = arrayOfNulls<String>(size)
    private val shared = HashMap<String, String>()
    private val lengths = HashMap<String, Int>()
    private var latitude = 0L

    fun read(section: String, row: Int, line: String) {
        when (section) {
            "@latitude" -> {
                latitude += line.toLong()
                latitudes[row] = (latitude / DEGREE_STEPS).toFloat()
            }

            "@longitude" -> {
                longitudes[row] = (line.toLong() / DEGREE_STEPS).toFloat()
            }

            "@name" -> {
                names[row] = line
            }

            "@feature" -> {
                features[row] = shared(line)
            }

            "@population" -> {
                populations[row] = line.toLong()
            }

            "@country" -> {
                countries[row] = shared(line)
            }

            "@admin1" -> {
                admin1s[row] = shared(line)
            }

            "@admin2" -> {
                admin2s[row] = shared(line)
            }

            "@zone" -> {
                zones[row] = line.toInt()
            }

            "@others" -> {
                others[row] = line
            }

            else -> {
                error("A line outside the table's sections: $line")
            }
        }
    }

    fun ended(section: String, rows: Int) {
        lengths[section] = rows
    }

    fun complete(): Boolean = COLUMNS.all { lengths[it] == names.size }

    private fun shared(code: String) = shared.getOrPut(code) { code }

    private companion object {
        val COLUMNS =
            listOf(
                "@latitude",
                "@longitude",
                "@name",
                "@feature",
                "@population",
                "@country",
                "@admin1",
                "@admin2",
                "@zone",
                "@others",
            )

        /** The table's coordinates are in 1/10,000 degrees. */
        const val DEGREE_STEPS = 10_000.0
    }
}
