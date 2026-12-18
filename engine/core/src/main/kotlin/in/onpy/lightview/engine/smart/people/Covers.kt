// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.models.map
import kotlin.math.abs

/** Must match the app's Choose cover page size. */
private const val COVER_PAGE = 12

/**
 * A face scoring under this ([People.Face.cover]) is never on Choose cover's first page. On public
 * faces, dark and blurred ones score under it and 97% of the rest over.
 */
private const val COVER_FLOOR = 0.7

/** At or over this cosine two faces are one shot, however far apart they were taken. */
private const val SAME = 0.90f

/** Within [BURST_MS] of each other, two faces at or over this cosine are one shot: a burst, or copies of one moment. */
private const val BURST = 0.75f
private const val BURST_MS = 60_000L

private const val PER_DAY = 2

private const val FALLBACK = 3

/** Past these the rest follow by score alone, bounding the cost. */
private const val SCAN = 240

private const val DAY_MS = 86_400_000L

/**
 * A first page of up to [COVER_PAGE] clear faces, one per shot, spread over days; then faces that repeat
 * none before them; then the repeats.
 */
internal fun coverOrder(
    faces: List<People.Face>,
    vectors: FaceGraph.Vectors,
    keyOf: (People.Face) -> String = { it.key.toString() },
): List<People.Face> {
    val order = faces.sortedWith(compareByDescending<People.Face> { it.cover }.thenBy(keyOf))
    val at = IntArray(order.size) { if (vectors.has(order[it].id)) vectors.indexOf(order[it].id) else -1 }
    val kept = ArrayList<Int>()
    val taken = BooleanArray(order.size)
    val repeat = BooleanArray(order.size)

    fun repeats(i: Int): Boolean =
        at[i] >= 0 &&
            kept.any { j ->
                val a = order[i].taken
                val b = order[j].taken
                val near = a != 0L && b != 0L && abs(a - b) <= BURST_MS
                at[j] >= 0 && vectors.cosine(at[i], at[j]).let { it >= SAME || (near && it >= BURST) }
            }

    fun keep(i: Int) {
        kept += i
        taken[i] = true
    }

    val clear = order.any { it.cover >= COVER_FLOOR }
    val floor = if (clear) COVER_FLOOR else Double.NEGATIVE_INFINITY
    val page = if (clear) COVER_PAGE else FALLBACK
    val perDay = HashMap<Long, Int>()
    val later = ArrayList<Int>()
    for (i in order.indices) {
        if (kept.size == page || order[i].cover < floor) break
        if (repeats(i)) {
            repeat[i] = true
            continue
        }
        val day = order[i].taken / DAY_MS
        if ((perDay[day] ?: 0) >= PER_DAY) {
            later += i
            continue
        }
        perDay.merge(day, 1, Int::plus)
        keep(i)
    }
    for (i in later) {
        if (kept.size == page) break
        if (repeats(i)) repeat[i] = true else keep(i)
    }
    kept.sort()
    var scanned = 0
    for (i in order.indices) {
        if (taken[i] || repeat[i]) continue
        if (scanned++ >= SCAN) break
        if (repeats(i)) repeat[i] = true else keep(i)
    }
    val (others, repeated) = order.indices.filter { !taken[it] }.partition { !repeat[it] }
    return (kept + others + repeated).map(order::get)
}
