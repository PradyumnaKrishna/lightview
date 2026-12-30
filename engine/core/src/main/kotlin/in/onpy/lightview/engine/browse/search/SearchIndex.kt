// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.db.DAY_MILLIS
import `in`.onpy.lightview.engine.data.db.Memo
import `in`.onpy.lightview.engine.data.db.SHOWN_MARK
import `in`.onpy.lightview.engine.data.db.TableChanges
import `in`.onpy.lightview.engine.data.db.startMillis
import `in`.onpy.lightview.engine.media.places.AreaCode
import `in`.onpy.lightview.engine.media.places.PlaceLevel
import `in`.onpy.lightview.engine.smart.people.PersonMoves
import `in`.onpy.lightview.engine.source.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.time.Duration
import java.time.LocalDate
import java.util.BitSet
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One photo a search may show, as the candidates query reads it: [day] on the clock where it was
 * taken; [tile] what its tile shows, when asked for; [matchesWords] and [matchesAsWords] whether
 * [NameMatch.words] and [NameMatch.asWords] name it; [collections] those it is in, by [PhotoCollection] bit. A column no clause asked
 * for is null, empty or 0.
 */
internal class Row(
    val id: String,
    val contentKey: String,
    val day: LocalDate,
    val latitude: Double?,
    val country: String?,
    val admin1: String?,
    val admin2: String?,
    val placeId: String?,
    val fingerprint: String?,
    val camera: String,
    val types: Int,
    val collections: Int = 0,
    val tile: String = "",
    val matchesWords: Boolean = false,
    val matchesAsWords: Boolean = false,
)

/**
 * What words ask of the candidates query: [words] and [asWords], an unsure reading's words searched
 * as words, FTS4 queries ([docQuery]'s, "" for none), flag the rows they name; with [scoredKeys],
 * only those rows and the ones whose content key is among [scoredKeys] are read.
 */
internal class NameMatch(val words: String, val asWords: String = "", val scoredKeys: Collection<String>? = null)

/**
 * The rows of a candidates list ([Row] by index) that one clause holds for: [inside] those it
 * holds for, and for a city, [ring] the others in its ring around it with how far out, in km.
 */
internal class Holding(val inside: BitSet, val ring: Map<Int, Double> = emptyMap())

/** What is in Android's trash now, by item ID. */
fun interface TrashedItems {
    fun ids(): Set<String>
}

/**
 * Search's reads of the catalog: the photos a search's clauses keep, as narrowly as SQL can tell,
 * and what each clause holds among them, as sets; words are matched through [docs]. Also the
 * library's names for reading words.
 *
 * @param trash what is in Android's trash, read only for a search that looks there
 * @param home the phone's region, for a photo whose season depends on where it was taken but which
 *   has no position
 * @param refreshNames how often at most the names are read again while the library changes
 * @param nanos a monotonic clock, for [refreshNames]
 * @param background where the names are read again
 */
class SearchIndex(
    private val db: CatalogDatabase,
    private val moves: PersonMoves = PersonMoves(),
    private val trash: TrashedItems? = null,
    internal val home: () -> String? = { Locale.getDefault().country.ifEmpty { null } },
    private val refreshNames: Duration = Duration.ofSeconds(5),
    private val nanos: () -> Long = System::nanoTime,
    private val background: Executor = Dispatchers.IO.asExecutor(),
) {
    private val docs = SearchDocs(db)

    /** Writes the documents of items changed since, so [candidates] matches words against what they are now. */
    internal fun refreshDocs() = docs.refresh()

    /**
     * Every photo shown that [narrow] and [match] may hold for, newest first, as far as SQL can tell
     * and keeping a city's ring unless not [ring]; [holding] settles each clause over them. A row
     * holds only the columns [held]'s clauses need. [match] matches the documents as of the last
     * [refreshDocs].
     *
     * @param tiles whether to read what each photo's tile shows ([Row.tile]), for browsing by day
     */
    internal fun candidates(
        narrow: List<Clause>,
        held: List<Clause> = narrow,
        match: NameMatch? = null,
        tiles: Boolean = false,
        ring: Boolean = true,
    ): List<Row> {
        fun positive(kind: Kind) = narrow.firstOrNull { it.kind == kind && it.mode != Mode.None }

        fun negative(kind: Kind) = narrow.filter { it.kind == kind && it.mode == Mode.None }
        val people = positive(Kind.Person)
        val places = positive(Kind.Place)
        val types = positive(Kind.Type)
        val cameras = positive(Kind.Camera)
        val collections = narrow.collections()
        val trashed = if (PhotoCollection.Trash in collections) trash?.ids().orEmpty() else emptySet()
        val days = narrow.filter { it.kind == Kind.Dates && it.mode != Mode.None }.mapNotNull(::hull)
        val from = days.maxOfOrNull { it.start }
        val to = days.minOfOrNull { it.endInclusive }
        val needs = held.flatMap { it.values }

        fun needs(kind: Kind) = needs.any { it.kind == kind }
        return db.searchQueries
            .candidates(
                withPlaces = needs(Kind.Place) || needs.any { it is Filter.Season },
                withPeople = needs(Kind.Person),
                withCameras = needs(Kind.Camera),
                withCollections = needs(Kind.Collection),
                leftOut = if (PhotoCollection.Archive in collections) LEFT_OUT else LEFT_OUT + "archived",
                trashed = trashed.take(TRASHED_IN_SQL),
                typeBits = needs.filterIsInstance<Filter.Type>().mask(),
                withTiles = tiles,
                rawExtensions = MediaKind.rawExtensions,
                fromMillis = from?.startMillis(),
                toMillis = to?.plusDays(1)?.startMillis(),
                anyPlace = places == null,
                places = places.only<Filter.Place>().map { it.id },
                ring = ring,
                notPlaces = negative(Kind.Place).flatMap { it.only<Filter.Place>() }.map { it.id },
                peopleNeeded = people.needed(),
                people = people.only<Filter.Person>().map { moves.resolve(it.id) },
                notPeople = negative(Kind.Person).flatMap { it.only<Filter.Person>() }.map { moves.resolve(it.id) },
                anyWords = match?.scoredKeys == null,
                words = match?.words.orEmpty(),
                asWords = match?.asWords.orEmpty(),
                scored = match?.scoredKeys.orEmpty(),
                anyType = types == null,
                types = types.only<Filter.Type>().mask(),
                notTypes = negative(Kind.Type).flatMap { it.only<Filter.Type>() }.mask(),
                anyCamera = cameras == null,
                cameras = cameras.only<Filter.Camera>().map { it.name },
                notCameras = negative(Kind.Camera).flatMap { it.only<Filter.Camera>() }.map { it.name },
                anyCollection = collections.isEmpty(),
                collections = collections.mask(),
                notCollections =
                    negative(Kind.Collection).flatMap { it.only<Filter.Collection>() }.map { it.collection }.mask(),
            ) {
                id,
                contentKey,
                millis,
                latitude,
                country,
                admin1,
                admin2,
                placeId,
                fingerprint,
                camera,
                mask,
                inCollections,
                tile,
                matchesWords,
                matchesAsWords,
                ->
                Row(
                    id,
                    contentKey,
                    LocalDate.ofEpochDay(Math.floorDiv(millis, DAY_MILLIS)),
                    latitude,
                    country,
                    admin1,
                    admin2,
                    placeId,
                    fingerprint,
                    camera,
                    mask.toInt(),
                    inCollections.toInt(),
                    tile,
                    matchesWords,
                    matchesAsWords,
                )
            }.executeAsList()
    }

    /** The photos every one of [chosen] holds for, without a city's ring, newest first. */
    internal fun shown(chosen: List<Clause>, tiles: Boolean = false): List<Row> {
        val rows = candidates(chosen, tiles = tiles, ring = false)
        val holds = chosen.map { holding(it, rows).inside }
        return rows.filterIndexed { i, _ -> holds.all { it[i] } }
    }

    /**
     * IDs of [shown], for browsing the photos a search's clauses keep by date. Kept for the last
     * clauses until the library changes, as the grid asks again for every page and its count.
     */
    fun browse(chosen: List<Clause>): List<String> = browsed[chosen to browseChanges.count]

    private val browseChanges by lazy {
        TableChanges(
            db.browseQueries.days(SHOWN_MARK, null, null, null, null),
            db.searchQueries.vocabularyPeople(),
            db.searchQueries.vocabularyPlaces(),
        )
    }

    private val browsed = Memo<Pair<List<Clause>, Long>, List<String>> { (chosen, _) -> shown(chosen).map { it.id } }

    /** A search's IDs can name most of the library; the names ([vocabulary]) are small and slow to read, so they stay. */
    fun release() = browsed.clear()

    /** Which of [rows] [clause] holds for: people and places by a small indexed read each, the rest by their columns. */
    internal fun holding(clause: Clause, rows: List<Row>): Holding {
        val each = clause.values.map { value(it, rows) }
        val inside = BitSet(rows.size)
        val ring = HashMap<Int, Double>()
        when (clause.mode) {
            Mode.Any -> {
                each.forEach { inside.or(it.first) }
                each.forEach { (_, r) -> r.forEach { (i, km) -> if (!inside[i]) ring.merge(i, km, ::minOf) } }
            }

            Mode.All -> {
                inside.set(0, rows.size)
                each.forEach { inside.and(it.first) }
            }

            Mode.None -> {
                each.forEach { inside.or(it.first) }
                inside.flip(0, rows.size)
            }
        }
        return Holding(inside, ring)
    }

    private fun value(value: Filter, rows: List<Row>): Pair<BitSet, Map<Int, Double>> {
        val inside = BitSet(rows.size)
        var ring: Map<Int, Double> = emptyMap()

        fun mark(holds: (Row) -> Boolean) = rows.forEachIndexed { i, row -> if (holds(row)) inside.set(i) }
        when (value) {
            is Filter.Person -> {
                val prints =
                    db.searchQueries
                        .fingerprintsOf(moves.resolve(value.id))
                        .executeAsList()
                        .toHashSet()
                mark { it.fingerprint in prints }
            }

            is Filter.Place -> {
                val place = db.searchQueries.placeLevel(value.id).executeAsOneOrNull() ?: return inside to ring
                when (PlaceLevel.of(place.level)) {
                    PlaceLevel.Country -> {
                        mark { it.country == place.country_code }
                    }

                    PlaceLevel.Region -> {
                        mark { it.country == place.country_code && it.admin1 == place.admin1 }
                    }

                    PlaceLevel.District -> {
                        mark {
                            it.country == place.country_code && it.admin1 == place.admin1 &&
                                it.admin2 == place.admin2
                        }
                    }

                    PlaceLevel.Locality -> {
                        mark { it.placeId == place.id }
                    }

                    PlaceLevel.City -> {
                        val area = db.searchQueries.areaOf(place.id).executeAsList()
                        val within = area.filter { it.inside == 1L }.mapTo(HashSet()) { it.asset_id }
                        val near = area.filter { it.inside == 0L }.associate { it.asset_id to it.km }
                        mark { it.placeId == place.id || it.id in within }
                        ring =
                            buildMap {
                                rows.forEachIndexed { i, row -> if (!inside[i]) near[row.id]?.let { put(i, it) } }
                            }
                    }
                }
            }

            is Filter.Days -> {
                mark { !it.day.isBefore(value.from) && !it.day.isAfter(value.to) }
            }

            is Filter.Season -> {
                val matcher = SeasonMatcher(value, home())
                mark { matcher.holds(it.day, it.latitude, it.country) }
            }

            is Filter.Month -> {
                mark { it.day.month == value.month && (value.year == null || it.day.year == value.year) }
            }

            is Filter.Camera -> {
                mark { it.camera == value.name }
            }

            is Filter.Type -> {
                mark { it.types and value.type.bit != 0 }
            }

            is Filter.Collection -> {
                mark { it.collections and value.collection.bit != 0 }
            }
        }
        return inside to ring
    }

    internal fun places(limit: Int = 200): List<PlaceCount> =
        vocabulary()
            .entries
            .filter { it.standing == Standing.Place && it.own }
            .sortedWith(compareByDescending<Entry> { it.photos }.thenBy { it.pick.label })
            .take(limit)
            .map { PlaceCount((it.pick.value as Filter.Place).id, it.pick.label, it.photos) }

    private class Built(val changes: Long, val at: Long, val vocabulary: Vocabulary)

    @Volatile private var built: Built? = null

    private val rebuilding = AtomicBoolean()

    /**
     * Who and where the library names, for reading search words. Read in full only the first time;
     * once what it reads changes, the last names are given while they are read again in the
     * [background], at most every [refreshNames]: reading takes hundreds of ms on a phone, and while
     * a sync or the place, face or image pass writes, the tables change with almost every batch.
     */
    internal fun vocabulary(): Vocabulary {
        val last = built ?: return synchronized(rebuilding) { built ?: build() }.vocabulary
        val stale = last.changes != nameChanges.count && nanos() - last.at >= refreshNames.toNanos()
        if (stale && rebuilding.compareAndSet(false, true)) {
            background.execute {
                try {
                    synchronized(rebuilding) { build() }
                } finally {
                    rebuilding.set(false)
                }
            }
        }
        return last.vocabulary
    }

    private fun build(): Built {
        // Counted before reading: a write meanwhile is read next time.
        val changes = nameChanges.count
        val at = nanos()
        return Built(changes, at, Vocabulary.of(names())).also { built = it }
    }

    private val nameChanges by lazy {
        TableChanges(
            db.searchQueries.vocabularyPeople(),
            db.searchQueries.vocabularyPlaces(),
            db.browseQueries.cameras(),
        )
    }

    private fun names(): Names =
        Names(
            db.searchQueries
                .vocabularyPeople()
                .executeAsList()
                .map { NamedPerson(it.id, it.name, it.photos) },
            db.searchQueries.vocabularyPlaces().executeAsList().let { rows ->
                val names = rows.associate { it.id to it.name }
                rows.map {
                    val level = PlaceLevel.of(it.level)
                    // The region around it, else the country: what tells two places of one name apart.
                    val within =
                        it.country_code?.let { c ->
                            when (level) {
                                PlaceLevel.Country -> null
                                PlaceLevel.Region -> names[c] ?: c
                                else -> it.admin1?.let { a -> names[AreaCode.of(c, a).id] } ?: names[c] ?: c
                            }
                        }
                    NamedPlace(it.id, level, it.name, it.other_names?.split('|').orEmpty(), it.photos, within)
                }
            },
            db.browseQueries
                .cameras()
                .executeAsList()
                .map { CameraCount(it.camera, it.count) },
        )

    private companion object {
        /** `unshown_asset`'s reasons no search finds a photo. One missing is found only as one of the trash's. */
        val LEFT_OUT = listOf("skipped", "live_video", "hidden")

        /** Well under SQLite's 32,766 parameters. */
        const val TRASHED_IN_SQL = 10_000

        /** A clause's values, known to be [F]s by its kind; none for no clause. */
        inline fun <reified F : Filter> Clause?.only(): List<F> = this?.values.orEmpty().filterIsInstance<F>()

        /** How many of a clause's values a photo must have: all of them, or one. */
        fun Clause?.needed(): Long =
            when (this?.mode) {
                null -> 0L
                Mode.All -> values.size.toLong()
                else -> 1L
            }

        fun List<Filter.Type>.mask(): Long = fold(0L) { mask, it -> mask or it.type.bit.toLong() }

        fun Collection<PhotoCollection>.mask(): Long = fold(0L) { mask, it -> mask or it.bit.toLong() }

        /** The days a dates clause can't hold outside of, or null when it can't say (a season, say). */
        fun hull(clause: Clause): ClosedRange<LocalDate>? {
            val days = clause.values.map { it as? Filter.Days ?: return null }
            return when (clause.mode) {
                Mode.All -> days.maxOf { it.from }..days.minOf { it.to }
                else -> days.minOf { it.from }..days.maxOf { it.to }
            }
        }
    }
}

internal data class NamedPerson(val id: String, val name: String, val photos: Long)

/** [within]: the region around it, else its country; what tells two places of one name apart. */
internal data class NamedPlace(
    val id: String,
    val level: PlaceLevel,
    val name: String,
    val otherNames: List<String>,
    val photos: Long,
    val within: String? = null,
)

internal data class Names(val people: List<NamedPerson>, val places: List<NamedPlace>, val cameras: List<CameraCount>)

/** MediaType's bit in the candidates query's `types`. */
private val MediaType.bit get() = 1 shl ordinal

/** PhotoCollection's bit in the candidates query's `collections`. */
private val PhotoCollection.bit get() = 1 shl ordinal
