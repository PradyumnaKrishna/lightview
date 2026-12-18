// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import `in`.onpy.lightview.engine.media.places.AreaCode
import `in`.onpy.lightview.engine.media.places.Places
import java.io.ByteArrayOutputStream
import java.util.BitSet

/**
 * Every place of the place table, every region and every country, by its names: for a place typed
 * that the library has no photo of, so the search can step up to where it has some.
 *
 * Kept in flat arrays, names as UTF-8: the bundled table's 175,000 places, regions and countries
 * and their 353,000 names take about 12 MB this way, where objects for each would take over 100 MB.
 */
internal class Gazetteer(places: Places) {
    /**
     * A place as the table knows it: a place with its GeoNames ID, or a region or country.
     *
     * @property area the region it lies in, else its country; for a region or country, itself
     * @property small a place too small to have an area of its own (a village, Hampi), which a
     *   search steps up only to its region: a village's name is too often an ordinary word to stand
     *   for a whole country
     */
    data class Known(val name: String, val placeId: String?, val area: AreaCode, val small: Boolean = false) {
        /**
         * The place row IDs a search may step up to, in order: its own, its region's, then its
         * country's unless it is [small]. A step's index is how far it is from what was typed.
         */
        val stepUps: List<String>
            get() = listOfNotNull(placeId ?: area.id, area.region?.id, area.country.takeUnless { small })
    }

    // Known places by rank, most populous first; a region or country ranks with its most populous place.
    private val labels: ByteArray
    private val labelEnds: IntArray
    private val ids: IntArray // GeoNames ID, or -1 for a region or country
    private val areas: IntArray // into areaCodes: a region's or country's AreaCode.id
    private val areaCodes: Array<String>
    private val small: BitSet

    // Every name's key, sorted by its bytes, then by rank: one run of bytes and where each key starts.
    private val keys: ByteArray
    private val keyStarts: IntArray
    private val keyRanks: IntArray

    init {
        val label = ByteArrayOutputStream()
        val ends = IntArrayList()
        val idList = IntArrayList()
        val areaList = IntArrayList()
        val codes = LinkedHashMap<String, Int>()
        val smallSet = BitSet()
        val names = ArrayList<ByteArray>()
        val ranks = IntArrayList()

        fun known(name: String, id: Int, area: String, isSmall: Boolean): Int {
            val rank = ends.size
            name.toByteArray().let { label.write(it, 0, it.size) }
            ends += label.size()
            idList += id
            areaList += codes.getOrPut(area) { codes.size }
            if (isSmall) smallSet.set(rank)
            return rank
        }

        fun add(name: String, rank: Int) {
            val key = nameKeys(name).joinToString(" ")
            if (key.isNotEmpty()) {
                names += key.toByteArray()
                ranks += rank
            }
        }

        fun addAll(names: String, rank: Int) = names.split('|').forEach { if (it.isNotEmpty()) add(it, rank) }
        val seen = HashSet<String>()
        for (place in places.all().sortedByDescending { it.population }) {
            val country = place.country ?: continue
            val rank =
                known(
                    place.name,
                    place.id.toIntOrNull() ?: continue,
                    (place.region ?: country).code.id,
                    place.areaKm == null,
                )
            add(place.name, rank)
            addAll(place.otherNames, rank)
            for (area in listOfNotNull(place.region, country)) {
                val name = area.name ?: continue
                if (!seen.add(area.code.id)) continue
                val r = known(name, -1, area.code.id, false)
                add(name, r)
                addAll(area.otherNames, r)
            }
        }
        labels = label.toByteArray()
        labelEnds = ends.toArray()
        ids = idList.toArray()
        areas = areaList.toArray()
        areaCodes = codes.keys.toTypedArray()
        small = smallSet

        val order =
            names.indices.sortedWith { x, y ->
                compareUnsigned(names[x], 0, names[x].size, names[y], 0, names[y].size).takeIf { it != 0 }
                    ?: (ranks[x] - ranks[y])
            }
        val text = ByteArrayOutputStream()
        val starts = IntArrayList()
        val sortedRanks = IntArrayList()
        var last: ByteArray? = null
        var lastRank = -1
        for (i in order) {
            if (ranks[i] == lastRank && names[i].contentEquals(last)) continue
            last = names[i]
            lastRank = ranks[i]
            starts += text.size()
            text.write(names[i], 0, names[i].size)
            sortedRanks += ranks[i]
        }
        starts += text.size()
        keys = text.toByteArray()
        keyStarts = starts.toArray()
        keyRanks = sortedRanks.toArray()
    }

    /**
     * The places [keys] spell exactly, the most populous first; else, when [typos], those they
     * spell with the fewest typos (a typo or two).
     */
    fun find(keys: List<String>, typos: Boolean): List<Known> {
        val typed = keys.joinToString(" ")
        if (typed.isEmpty()) return emptyList()
        val bytes = typed.toByteArray()
        val first = lowerBound(bytes)
        var end = first
        while (end < size && compare(end, bytes) == 0) end++
        if (end > first) return (first until end).map { known(keyRanks[it]) }
        val limit = typosAllowed(typed.length)
        if (!typos || limit == 0) return emptyList()
        val letter = typed.substring(0, Character.charCount(typed.codePointAt(0))).toByteArray()
        var best = limit + 1
        val found = ArrayList<Int>()
        var i = lowerBound(letter)
        while (i < size && startsWith(i, letter)) {
            val name = String(this.keys, keyStarts[i], keyStarts[i + 1] - keyStarts[i])
            if (name.count { it == ' ' } + 1 == keys.size) {
                val d = editDistance(typed, name, minOf(limit, best))
                if (d < best) {
                    best = d
                    found.clear()
                }
                if (d == best && d <= limit) found += keyRanks[i]
            }
            i++
        }
        return found.sorted().distinct().map(::known)
    }

    private val size get() = keyRanks.size

    private fun known(rank: Int): Known {
        val id = ids[rank]
        val start = if (rank == 0) 0 else labelEnds[rank - 1]
        return Known(
            name = String(labels, start, labelEnds[rank] - start),
            placeId = id.takeIf { it >= 0 }?.toString(),
            area = AreaCode(areaCodes[areas[rank]]),
            small = small[rank],
        )
    }

    /** The first key not before [typed]. */
    private fun lowerBound(typed: ByteArray): Int {
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compare(mid, typed) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** Key [i] against [typed], byte by byte, unsigned: UTF-8's order is the code points'. */
    private fun compare(i: Int, typed: ByteArray): Int {
        val start = keyStarts[i]
        return compareUnsigned(keys, start, keyStarts[i + 1], typed, 0, typed.size)
    }

    private fun startsWith(i: Int, prefix: ByteArray): Boolean {
        val start = keyStarts[i]
        return keyStarts[i + 1] - start >= prefix.size &&
            compareUnsigned(keys, start, start + prefix.size, prefix, 0, prefix.size) == 0
    }

    /** As java.util.Arrays.compareUnsigned, which Android has only from API 33 (minSdk is 31). */
    private fun compareUnsigned(a: ByteArray, aFrom: Int, aTo: Int, b: ByteArray, bFrom: Int, bTo: Int): Int {
        val n = minOf(aTo - aFrom, bTo - bFrom)
        for (k in 0 until n) {
            val d = (a[aFrom + k].toInt() and 0xFF) - (b[bFrom + k].toInt() and 0xFF)
            if (d != 0) return d
        }
        return (aTo - aFrom) - (bTo - bFrom)
    }

    /** A growable IntArray, without boxing each value. */
    private class IntArrayList {
        private var values = IntArray(1024)
        var size = 0
            private set

        operator fun plusAssign(value: Int) {
            if (size == values.size) values = values.copyOf(size * 2)
            values[size++] = value
        }

        operator fun get(i: Int) = values[i]

        fun toArray(): IntArray = values.copyOf(size)
    }
}
