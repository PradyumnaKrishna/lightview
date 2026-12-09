// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.search

/**
 * What a name stands for at one place in the words, best first: a person's whole name, a place, a
 * camera, a word for a type or a mark, then part of a person's name.
 */
internal enum class Standing { WholePerson, Place, Camera, Type, Mark, PartOfPerson }

/**
 * One name the words can match, with the value it picks. Of two of one [standing], [own] comes first
 * (a place's own name before another's other name: "New Delhi" is also one of Delhi's; a camera's
 * whole name before its model), then the lower [level] (a city before its district or region), then
 * the one with more [photos].
 */
internal data class Entry(
    val keys: List<String>,
    val pick: Pick,
    val photos: Long,
    val standing: Standing,
    val own: Boolean = true,
    val level: Int = 0,
) {
    val joined: String = keys.joinToString(" ")
}

/** The library's names: its named people, places, cameras, and the words for kinds of item and for the owner's marks. */
internal class Vocabulary(val entries: List<Entry>) {
    private val byFirst: Map<String, List<Entry>> = entries.groupBy { it.keys.first() }

    /** Whole names of people and places: a typo of part of a name is too often a word ("brain"). */
    private val fuzzy: Map<Int, List<Entry>> =
        entries
            .filter { it.standing == Standing.Place || it.standing == Standing.WholePerson }
            .groupBy { it.keys.size }

    private val picks: Map<Filter, Pick> =
        entries.filter { it.own && it.standing != Standing.PartOfPerson }.associate { it.pick.value to it.pick }

    /** What [value] is called, when the library names it. */
    fun pick(value: Filter): Pick? = picks[value]

    /** The longest name at [at], or null. */
    fun exact(tokens: List<Token>, at: Int): Read? {
        val candidates =
            byFirst[tokens[at].key].orEmpty().filter { e ->
                at + e.keys.size <= tokens.size && e.keys.indices.all { tokens[at + it].key == e.keys[it] }
            }
        val longest = candidates.maxOfOrNull { it.keys.size } ?: return null
        return read(candidates.filter { it.keys.size == longest }, at)
    }

    /**
     * A person or place the words at [at] spell with a typo. Only for words of 5 letters or more
     * with the right first letter: shorter, an ordinary word is a typo away from some name ("park"
     * from Mark, "home" from Rome), and never for a common word ("water" from Walter).
     */
    fun near(tokens: List<Token>, at: Int): Read? {
        var best: List<Entry> = emptyList()
        var bestDistance = Int.MAX_VALUE
        for ((words, entries) in fuzzy) {
            if (at + words > tokens.size) continue
            val typed = tokens.key(at, at + words)
            if (typed.length < 5 || typed in COMMON_WORDS) continue
            for (e in entries) {
                if (typed[0] != e.joined[0]) continue
                val limit = typosAllowed(e.joined.length)
                val d = editDistance(typed, e.joined, limit)
                if (d > limit || d > bestDistance) continue
                if (d < bestDistance) best = emptyList()
                bestDistance = d
                best = best + e
            }
        }
        return read(best, at)?.copy(guessed = true)
    }

    /** What the names mean: the likeliest, with those alike in standing, own name and level (another Priya, another Paris). */
    private fun read(entries: List<Entry>, at: Int): Read? {
        val ordered =
            entries
                .sortedWith(
                    compareBy<Entry> { it.standing }
                        .thenByDescending { it.own }
                        .thenBy { it.level }
                        .thenByDescending { it.photos },
                ).distinctBy { it.pick.value }
        val best = ordered.firstOrNull() ?: return null
        val alike =
            ordered
                .filter {
                    it.standing == best.standing && it.own == best.own && it.level == best.level &&
                        it.keys.size == best.keys.size
                }.map { it.pick }
        return Read(
            alike,
            at,
            best.keys.size,
            candidates = alike.takeIf { it.size > 1 }.orEmpty(),
            wholePerson = best.standing == Standing.WholePerson,
        )
    }

    companion object {
        private val TYPE_WORDS =
            listOf(
                "video" to MediaType.Video,
                "videos" to MediaType.Video,
                "screenshot" to MediaType.Screenshot,
                "screenshots" to MediaType.Screenshot,
                "panorama" to MediaType.Panorama,
                "panoramas" to MediaType.Panorama,
                "raw" to MediaType.Raw,
                "live photo" to MediaType.LivePhoto,
                "live photos" to MediaType.LivePhoto,
                "motion photo" to MediaType.MotionPhoto,
                "motion photos" to MediaType.MotionPhoto,
            )

        private val MARK_WORDS =
            listOf(
                "favorite" to OwnerMark.Favorite,
                "favorites" to OwnerMark.Favorite,
                "favourite" to OwnerMark.Favorite,
                "favourites" to OwnerMark.Favorite,
                "archived" to OwnerMark.Archived,
                "archive" to OwnerMark.Archived,
            )

        fun of(names: Names): Vocabulary {
            val entries = ArrayList<Entry>()
            for (p in names.people) {
                val keys = nameKeys(p.name)
                val pick = Pick(Filter.Person(p.id), p.name)
                if (keys.isNotEmpty()) entries += Entry(keys, pick, p.photos, Standing.WholePerson)
                // Part of a name, "reuben" or "reuben stephen" for Reuben Stephen Noscrubs; never one
                // word that is a common word ("white" of Walter White).
                for (n in 1 until keys.size) {
                    for (part in keys.windowed(n).distinct()) {
                        val word = part.singleOrNull()
                        if (word != null && (word.length <= 2 || word in CONNECTORS || word in COMMON_WORDS)) continue
                        entries += Entry(part, pick, p.photos, Standing.PartOfPerson)
                    }
                }
            }
            // Two places of one name and level each say where they are: "Paris · Texas". A city and its
            // region of one name (Delhi) are told apart by their level instead.
            val shared =
                names.places
                    .groupingBy { it.name.lowercase() to it.level }
                    .eachCount()
                    .filterValues { it > 1 }
                    .keys
            for (p in names.places) {
                val shown =
                    if ((p.name.lowercase() to p.level) in shared && p.within != null) {
                        "${p.name} · ${p.within}"
                    } else {
                        p.name
                    }
                val pick = Pick(Filter.Place(p.id), shown)
                val level = p.level.ordinal
                val own = nameKeys(p.name)
                if (own.isNotEmpty()) entries += Entry(own, pick, p.photos, Standing.Place, level = level)
                // An other name that is a common word is that word: Paris's Temple quarter isn't "temple".
                for (keys in p.otherNames.map(::nameKeys).distinct()) {
                    if (keys.isEmpty() || keys == own || (keys.size == 1 && keys[0] in COMMON_WORDS)) continue
                    entries += Entry(keys, pick, p.photos, Standing.Place, own = false, level = level)
                }
            }

            // A camera by its whole name, or by its model from the first word on ("iphone", "pixel
            // 9a"); never its make alone ("apple" pie) nor a later word ("pro").
            for (c in names.cameras) {
                val keys = nameKeys(c.name)
                val pick = Pick(Filter.Camera(c.name), c.name)
                if (keys.isNotEmpty()) entries += Entry(keys, pick, c.count, Standing.Camera)
                for (end in 2 until keys.size + 1) {
                    val part = keys.subList(1, end)
                    if (part.joinToString("").length > 2 && part.singleOrNull() !in COMMON_WORDS) {
                        entries += Entry(part, pick, c.count, Standing.Camera, own = false)
                    }
                }
            }
            for ((word, type) in TYPE_WORDS) {
                entries += Entry(nameKeys(word), Pick(Filter.Type(type), word), 0, Standing.Type)
            }
            for ((word, mark) in MARK_WORDS) {
                entries += Entry(nameKeys(word), Pick(Filter.Mark(mark), word), 0, Standing.Mark)
            }
            return Vocabulary(entries)
        }
    }
}
