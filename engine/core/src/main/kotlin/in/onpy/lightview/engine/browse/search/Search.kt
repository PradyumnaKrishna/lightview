// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.media.places.Places
import `in`.onpy.lightview.engine.smart.photosearch.PhotoScores
import `in`.onpy.lightview.engine.smart.photosearch.PhotoSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.BitSet
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

/**
 * A search: typed words fill clauses with the names they read, and only what is left goes to
 * names and the image model.
 *
 * The photos the clauses keep are read in one scan ([SearchIndex.candidates]), narrowed by the
 * clauses as far as SQL can tell and by the words to the photos they can find; every clause, set by
 * hand or typed, is then settled over those rows the same way. Only when the words find none of the
 * clauses' photos is the scan read again without them, to show the clauses' photos. The results
 * come in tiers: every clause holding; for a city, the photos in its ring around it next; then,
 * when the reading is unsure, the typed words searched as words within the clauses set by hand, the
 * image model seeing only words it can read (never a person's or a place's name, which it reads as
 * something else: "robin" as a bird).
 *
 * @param loadPlaces the place table, read only when words look like a place the library has no
 *   photo of, to step up to the region or country around it
 */
class Search internal constructor(
    private val index: SearchIndex,
    private val photoSearch: PhotoScores?,
    private val clock: Clock,
    private val catalog: CatalogDatabase,
    private val loadPlaces: (() -> Places)? = null,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    /** Every city's names (about 12 MB), kept from its first build until [release]. */
    @Volatile private var gazetteer: Gazetteer? = null

    /**
     * Words fill clauses with the names they read, and the rest match names and, once Photo search
     * is ready, what is in a photo. A result's items are read with `Timeline.itemsOf`.
     */
    suspend fun search(request: SearchRequest): SearchAnswer =
        withContext(io) {
            val chosen = request.chosen
            val (vocabulary, vocabularyTime) = measureTimedValue { index.vocabulary() }
            // "Today" is the owner's day, not UTC's.
            val today = LocalDate.now(clock.withZone(ZoneId.systemDefault()))
            val (reading, readingTime) =
                measureTimedValue {
                    Reader.read(
                        request.text,
                        ReadingContext(
                            vocabulary,
                            today,
                            index.home(),
                            request.declined,
                            chosen.filter { it.mode != Mode.None }.mapTo(HashSet()) { it.kind },
                            request.picks,
                            loadPlaces?.let { load -> { gazetteer(load) } },
                        ),
                    )
                }
            val clauses = chosen + reading.chips.map { it.clause }
            val scorer = Scorer()
            val match = nameMatch(reading, scorer)
            val docsTime = measureTime { if (match != null) index.refreshDocs() }
            var scanTime = Duration.ZERO
            var scanned = 0

            fun scan(narrow: List<Clause>, match: NameMatch? = null): List<Row> {
                val (rows, time) = measureTimedValue { index.candidates(narrow, clauses, match) }
                scanTime += time
                scanned += rows.size
                return rows
            }

            /** The tiers of [rows]; with [ranked] false, the clauses' photos whatever the words, newest first. */
            suspend fun answer(rows: List<Row>, ranked: Boolean): SearchAnswer {
                val holdings = clauses.map { index.holding(it, rows) }
                val tiers = Tiers(rows.size, holdings)
                val order: (Collection<Int>) -> List<Int> =
                    if (!ranked || (reading.forNames.isBlank() && reading.forRanking.isBlank())) {
                        { it.sortedWith(compareBy({ i -> tiers.ring[i] ?: 0.0 }, { i -> i })) }
                    } else {
                        val named = rows.named(match?.words) { it.matchesWords }
                        val scores = scorer.scores(reading.forRanking, reading.against, rows)
                        val floor = floor(clauses.any { it.narrows })
                        ({ rank(it, named, scores, floor) })
                    }
                val items = ArrayList(order(tiers.inside.rows()))
                val sections = ArrayList<Section>()
                val nearby = order(tiers.ring.keys)
                if (nearby.isNotEmpty()) {
                    sections += Section(items.size, Section.Kind.Nearby)
                    items += nearby
                }
                if (reading.asWords != null) {
                    val byHand = Tiers(rows.size, holdings.take(chosen.size))
                    val seen = items.toHashSet()
                    val asWords =
                        rank(
                            byHand.inside.rows() + byHand.ring.keys.sorted(),
                            rows.named(match?.asWords) { it.matchesAsWords },
                            scorer.scores(reading.asWords, reading.against, rows),
                            floor(chosen.any { it.narrows }),
                        ).filterNot(seen::contains)
                    if (asWords.isNotEmpty() && items.isNotEmpty()) {
                        sections += Section(items.size, Section.Kind.OtherMatches)
                    }
                    items += asWords
                }
                val ids = items.map { rows[it].id }
                return SearchAnswer(
                    reading.chips,
                    reading.forNames,
                    ids,
                    sections,
                    scorer.status(),
                    reading.declined,
                    SearchCost(
                        vocabularyTime,
                        readingTime,
                        docsTime,
                        scanTime,
                        scorer.cost.readNanos.nanoseconds,
                        scorer.cost.encodeNanos.nanoseconds,
                        scorer.cost.scoreNanos.nanoseconds,
                        scanned,
                    ),
                )
            }
            // An unsure reading's words are searched as words within the clauses set by hand, so
            // only a sure one's clauses narrow the scan.
            val narrow = if (reading.unsure) chosen else clauses
            val answer = answer(scan(narrow, match), ranked = true)
            // Words none of the clauses' photos match ("trip" in "trip to kerala") leave the clauses' photos.
            if (answer.items.isNotEmpty() || match == null || reading.unsure || clauses.isEmpty()) {
                return@withContext answer
            }
            answer(scan(narrow), ranked = false)
        }

    /**
     * What the candidates scan asks of the words: which rows they name, and for an unsure reading
     * which its words searched as words name; when Photo search's scores for them fit, only those
     * rows and the ones it scores are read.
     */
    private suspend fun nameMatch(reading: Reading, scorer: Scorer): NameMatch? {
        val words = docQuery(reading.forNames).orEmpty()
        val asWords = reading.asWords?.let { docQuery(it).orEmpty() }
        if (words.isEmpty() && asWords.isNullOrEmpty()) return null
        if (words.isEmpty() || asWords == "") return NameMatch(words, asWords.orEmpty())
        val scored = HashSet<String>()
        if (reading.forRanking.isNotBlank()) scorer.keys(reading.forRanking)?.let(scored::addAll)
        reading.asWords?.let { scorer.keys(it)?.let(scored::addAll) }
        return NameMatch(words, asWords.orEmpty(), scored.takeIf { it.size <= SCORED_IN_SQL })
    }

    /**
     * Names the words being typed may be heading for, best first: the last words typed as the start
     * of a person's, place's or camera's name, or of a word for a type. Reads no model, so it can run
     * at every key.
     */
    suspend fun suggest(text: String, limit: Int = 4): List<Suggestion> =
        withContext(io) {
            val tokens = tokens(text)
            if (tokens.isEmpty() || text.last().isWhitespace()) return@withContext emptyList()
            val entries = index.vocabulary().entries

            class Found(val suggestion: Suggestion, val tail: Int, val exact: Boolean)
            val found = LinkedHashMap<Filter, Found>()
            // The longest tail first: "new de" heads for New Delhi before "de" heads anywhere.
            for (n in minOf(3, tokens.size) downTo 1) {
                val tail = tokens.takeLast(n)
                val typed = tail.joinToString(" ") { it.key }
                if (typed.length < 2) continue
                for (e in entries) {
                    if (!e.joined.startsWith(typed) || e.pick.value in found) continue
                    found[e.pick.value] = Found(Suggestion(e.pick, e.photos, tail.first().start), n, e.joined == typed)
                }
            }
            found.values
                .sortedWith(
                    compareByDescending<Found> { it.exact }
                        .thenByDescending { it.tail }
                        .thenBy { it.suggestion.pick.value.kind }
                        .thenByDescending { it.suggestion.photos },
                ).take(limit)
                .map { it.suggestion }
        }

    /** Places to pick, most photos first, counted and labelled as their search chips are. */
    suspend fun places(): List<PlaceCount> = withContext(io) { index.places() }

    /** Every year with photos, the newest first. */
    suspend fun years(): List<YearCover> =
        withContext(io) {
            catalog.browseQueries
                .years()
                .executeAsList()
                .mapNotNull { row -> row.year?.let { YearCover(it.toInt(), row.id) } }
        }

    suspend fun cameras(): List<CameraCount> =
        withContext(io) {
            catalog.browseQueries
                .cameras()
                .executeAsList()
                .map { CameraCount(it.camera, it.count, makerOf(it.make), modelOf(it.make, it.model) ?: it.camera) }
        }

    /**
     * Readies a search ahead of the words: the library's names, the text tower when Photo search
     * is ready, and the gazetteer, whose first build takes seconds on a phone, so a word that may
     * be a place with no photos doesn't wait for it.
     */
    internal suspend fun prepare(): Unit =
        coroutineScope {
            launch(io) { index.vocabulary() }
            loadPlaces?.let { load -> launch(io) { gazetteer(load) } }
            photoSearch?.prepare()
        }

    /** Gives back what searches keep between them, once nobody can search: the app is out of sight. */
    internal fun release() {
        gazetteer = null
        index.release()
    }

    private fun gazetteer(load: () -> Places): Gazetteer =
        gazetteer ?: synchronized(this) { gazetteer ?: Gazetteer(load()).also { gazetteer = it } }

    /**
     * Photo search's scores for one search: each text encoded once, and at most [ENCODES] texts
     * besides the excluded words, as each costs a pass of the text tower. Asked library-wide at
     * [PhotoSearch.FILTER_FLOOR], so a narrowed tier's floor and a wider one's come from one answer.
     */
    private inner class Scorer {
        private val asked = HashMap<String, Map<String, Float>?>()
        private var encodes = 0
        private var unavailable: PhotoStatus.Unavailable? = null
        private var ready: PhotoStatus.Ready? = null
        var cost = PhotoSearch.Cost()
            private set

        /** Each of [rows]' score for [words] less its score for [excluded], NaN for none; null with none to ask. */
        suspend fun scores(words: String, excluded: String, rows: List<Row>): FloatArray? {
            if (words.isBlank()) return null
            val found = ask(words, PhotoSearch.FILTER_FLOOR) ?: return null
            // Every row's score for the excluded words counts, not only those past a floor.
            val against = excluded.takeIf { it.isNotBlank() }?.let { ask(it, -1f, counted = false) }.orEmpty()
            return FloatArray(rows.size) { i ->
                val key = rows[i].contentKey
                found[key]?.let { it - maxOf(0f, against[key] ?: 0f) } ?: Float.NaN
            }
        }

        fun status(): PhotoStatus = unavailable ?: ready ?: PhotoStatus.NotAsked

        /** The content keys [words] score for at all; null with no model to ask. */
        suspend fun keys(words: String): Set<String>? = ask(words, PhotoSearch.FILTER_FLOOR)?.keys

        private suspend fun ask(words: String, floor: Float, counted: Boolean = true): Map<String, Float>? {
            val search = photoSearch ?: return null
            if (words in asked) return asked[words]
            if (counted && encodes++ >= ENCODES) return null
            currentCoroutineContext().ensureActive()
            val answer =
                when (val s = search.scores(words, floor)) {
                    is PhotoSearch.Scores.NotAvailable -> {
                        unavailable = PhotoStatus.Unavailable(s.why)
                        null
                    }

                    is PhotoSearch.Scores.Ready -> {
                        if (ready == null) ready = PhotoStatus.Ready(search.indexingLeft())
                        cost += s.cost
                        s.byContent
                    }
                }
            asked[words] = answer
            return answer
        }
    }

    private companion object {
        const val ENCODES = 2

        /** Content keys bound into the scan at most, well under SQLite's 32,766 parameters. */
        const val SCORED_IN_SQL = 10_000
    }
}

/** A person or place already narrows the photos to the right ones, so weaker matches count. */
private val Clause.narrows get() = mode != Mode.None && (kind == Kind.Person || kind == Kind.Place)

private fun floor(narrowed: Boolean) = if (narrowed) PhotoSearch.FILTER_FLOOR else PhotoSearch.FLOOR

/**
 * The rows of a scan that every one of [holdings] holds for ([inside]), and the others in a city's
 * ring that every other holds for, with how far out, in km ([ring]).
 */
private class Tiers(n: Int, holdings: List<Holding>) {
    val inside = BitSet(n).apply { set(0, n) }
    val ring = HashMap<Int, Double>()

    init {
        holdings.forEach { inside.and(it.inside) }
        for (h in holdings) {
            for ((i, km) in h.ring) {
                if (!inside[i] && holdings.all { it === h || it.inside[i] }) ring.merge(i, km, ::minOf)
            }
        }
    }
}

/** The rows [query] names, by [flag]; every row when it names none. */
private fun List<Row>.named(query: String?, flag: (Row) -> Boolean): BitSet =
    BitSet(size).also { set -> forEachIndexed { i, r -> if (query.isNullOrEmpty() || flag(r)) set.set(i) } }

/**
 * [rows] in the order words rank them: those [named], best score first, then newest (rows come
 * newest first); then the others whose score reaches [floor], best first.
 *
 * @param scores Photo search's score per row, NaN for none
 */
private fun rank(rows: Collection<Int>, named: BitSet, scores: FloatArray?, floor: Float): List<Int> {
    fun score(i: Int) = scores?.get(i)?.takeUnless { it.isNaN() }
    val byScore = compareByDescending<Int> { score(it) ?: Float.NEGATIVE_INFINITY }.thenBy { it }
    val (byName, others) = rows.partition { named[it] }
    return byName.sortedWith(byScore) +
        others.filter { (score(it) ?: return@filter false) >= floor }.sortedWith(byScore)
}

/** The indices set, in order. */
private fun BitSet.rows(): List<Int> = stream().toArray().asList()
