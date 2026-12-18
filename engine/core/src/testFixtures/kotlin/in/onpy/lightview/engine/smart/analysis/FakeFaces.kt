// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.models.map
import `in`.onpy.lightview.engine.smart.derived.Int8Vector
import `in`.onpy.lightview.engine.smart.people.FaceGraph
import kotlin.math.sqrt
import kotlin.random.Random

/** People are random directions in 64 dimensions, their faces scattered a little around them. */
class FakeFaces(seed: Int = 7) {
    private val random = Random(seed)
    private val vectors = sortedMapOf<Long, FloatArray>()

    fun person(): FloatArray = unit(FloatArray(DIMENSION) { random.nextFloat() - 0.5f })

    fun face(id: Long, centre: FloatArray, spread: Float = 0.05f): FloatArray =
        unit(
            FloatArray(centre.size) { centre[it] + (random.nextFloat() - 0.5f) * spread * 2 },
        ).also { vectors[id] = it }

    fun between(id: Long, a: FloatArray, b: FloatArray): FloatArray =
        unit(FloatArray(a.size) { (a[it] + b[it]) / 2 }).also { vectors[id] = it }

    fun vectors(): FaceGraph.Vectors {
        val ids = vectors.keys.toList()
        val encoded = ids.map { Int8Vector.encode(vectors.getValue(it)) }
        return FaceGraph.Vectors(
            ids.toLongArray(),
            encoded.map { it.first },
            FloatArray(ids.size) { encoded[it].second },
        )
    }

    fun lists(): Map<Long, FaceGraph.Near> = HashMap<Long, FaceGraph.Near>().also { FaceGraph.update(it, vectors()) }

    companion object {
        const val DIMENSION = 64

        val GOOD = FaceQuality(size = 200, score = 0.9f, sharpness = 500f, yaw = 0f, pitch = 0f, norm = 30f)

        val FAIR = GOOD.copy(score = 0.65f)

        val POOR = GOOD.copy(size = 20)

        private fun unit(v: FloatArray): FloatArray {
            val n = sqrt(v.fold(0f) { s, x -> s + x * x })
            return FloatArray(v.size) { v[it] / n }
        }
    }
}
