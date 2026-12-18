// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived
import kotlin.math.sqrt

/** A vector of length one, so a cosine with another is their dot product. */
@JvmInline
value class UnitVector private constructor(val values: FloatArray) {
    companion object {
        /** [raw] scaled to length one, with the length it had; null for a zero, infinite or NaN vector. */
        fun of(raw: FloatArray): Pair<UnitVector, Float>? {
            val norm = sqrt(raw.fold(0.0) { s, x -> s + x * x }).toFloat()
            if (!(norm > 0f) || !norm.isFinite()) return null
            val values = FloatArray(raw.size) { raw[it] / norm }
            return if (values.all(Float::isFinite)) UnitVector(values) to norm else null
        }
    }
}
