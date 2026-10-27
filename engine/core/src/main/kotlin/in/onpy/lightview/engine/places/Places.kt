// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.places

import java.io.InputStream
import java.time.ZoneId
import java.util.zip.GZIPInputStream
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class Place(val city: String, val region: String?, val country: String?, val timeZone: ZoneId?)

/**
 * From the GeoNames table (CC BY 4.0, www.geonames.org). Taking the nearest town's zone, as ExifTool
 * does, is wrong only near zone borders. Places sit in 1° cells and a lookup searches the cell and its
 * neighbours; all ~170,000 take about 15 MB, so load for a naming pass and drop.
 */
class Places private constructor(
    private val latitudes: FloatArray,
    private val longitudes: FloatArray,
    private val places: Array<Place>,
    private val cells: Map<Int, IntArray>,
) {
    val size get() = places.size

    fun zoneAt(latitude: Double, longitude: Double): ZoneId? = nearest(latitude, longitude)?.timeZone

    fun nearest(latitude: Double, longitude: Double): Place? {
        var best = -1
        var bestKm = MAX_DISTANCE_KM
        val row = floor(latitude).toInt()
        val column = floor(longitude).toInt()
        for (dr in -1..1) {
            for (dc in -1..1) {
                val candidates = cells[cell(row + dr, Math.floorMod(column + dc + 180, 360) - 180)] ?: continue
                for (i in candidates) {
                    val km = distanceKm(latitude, longitude, latitudes[i].toDouble(), longitudes[i].toDouble())
                    if (km < bestKm) {
                        bestKm = km
                        best = i
                    }
                }
            }
        }
        return if (best < 0) null else places[best]
    }

    companion object {
        /**
         * Version of the bundled table; bump it whenever `places.tsv.gzip` is rebuilt, so
         * every photo is named again from kept metadata.
         */
        const val VERSION = 2L

        const val MAX_DISTANCE_KM = 50.0

        /** A zone this device's time-zone database does not know is dropped. */
        fun load(gzipped: InputStream): Places {
            val latitudes = ArrayList<Float>()
            val longitudes = ArrayList<Float>()
            val places = ArrayList<Place>()
            val names = HashMap<String, String>() // regions and countries repeat; share them
            val known = ZoneId.getAvailableZoneIds()
            val zones = HashMap<String, ZoneId?>()
            GZIPInputStream(gzipped).bufferedReader().useLines { lines ->
                for (line in lines) {
                    val fields = line.split('\t')
                    if (fields.size != 6 || fields[2].isEmpty()) continue
                    val latitude = fields[0].toFloatOrNull() ?: continue
                    val longitude = fields[1].toFloatOrNull() ?: continue
                    latitudes += latitude
                    longitudes += longitude
                    places +=
                        Place(
                            city = fields[2],
                            region = fields[3].ifEmpty { null }?.let { names.getOrPut(it) { it } },
                            country = fields[4].ifEmpty { null }?.let { names.getOrPut(it) { it } },
                            timeZone = zones.getOrPut(fields[5]) { fields[5].takeIf { it in known }?.let(ZoneId::of) },
                        )
                }
            }
            val cells =
                places.indices
                    .groupBy { cell(floor(latitudes[it].toDouble()).toInt(), floor(longitudes[it].toDouble()).toInt()) }
                    .mapValues { it.value.toIntArray() }
            return Places(latitudes.toFloatArray(), longitudes.toFloatArray(), places.toTypedArray(), cells)
        }

        private fun cell(row: Int, column: Int) = row * 360 + column

        private fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
            return 2 * 6371.0 * asin(sqrt(a))
        }
    }
}
