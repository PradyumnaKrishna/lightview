// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.places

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
