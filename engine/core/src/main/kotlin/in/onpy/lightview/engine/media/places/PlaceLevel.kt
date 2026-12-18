// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.places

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
