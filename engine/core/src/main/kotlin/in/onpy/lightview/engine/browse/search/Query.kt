// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import `in`.onpy.lightview.engine.smart.photosearch.PhotoSearch
import java.time.LocalDate
import kotlin.time.Duration
import `in`.onpy.lightview.engine.browse.search.Season as SeasonOfYear
import java.time.Month as MonthOfYear

/** A value a search can hold photos to, by ID; what it is called travels beside it ([Pick], [Chip]). */
sealed interface Filter {
    val kind: Kind

    data class Person(val id: String) : Filter {
        override val kind get() = Kind.Person
    }

    /** A row of the catalog's `place`: a country, region, district, city or locality. */
    data class Place(val id: String) : Filter {
        override val kind get() = Kind.Place
    }

    /** [to] inclusive. */
    data class Days(val from: LocalDate, val to: LocalDate) : Filter {
        init {
            require(!to.isBefore(from)) { "$from after $to" }
        }

        override val kind get() = Kind.Dates
    }

    /** As it falls where each photo was taken; one that spans New Year is the year's it starts in. */
    data class Season(val season: SeasonOfYear, val year: Int? = null) : Filter {
        override val kind get() = Kind.Dates
    }

    data class Month(val month: MonthOfYear, val year: Int? = null) : Filter {
        override val kind get() = Kind.Dates
    }

    /** By its make and model, as the cameras facet names it. */
    data class Camera(val name: String) : Filter {
        override val kind get() = Kind.Camera
    }

    data class Type(val type: MediaType) : Filter {
        override val kind get() = Kind.Type
    }

    data class Collection(val collection: PhotoCollection) : Filter {
        override val kind get() = Kind.Collection
    }
}

/** In the order suggestions of one standing come. */
enum class Kind { Person, Place, Dates, Camera, Type, Collection }

/**
 * Where a search can look besides everything shown. What is in [Archive], or in Android's [Trash], is found only by a
 * search that names it; an archived favorite is in the archive alone. No words name those two, which
 * would bring them into searches that never meant them.
 */
enum class PhotoCollection { Favorites, Archive, Trash }

enum class Season { Spring, Summer, Monsoon, Autumn, Winter }

/** [All]: every value holds (people together); [Any]: one of them ("goa or kerala"); [None]: none of them ("not screenshots"). */
enum class Mode { All, Any, None }

/** One condition on a search's photos: values of one kind, combined by [mode]. Clauses hold together. */
data class Clause(val values: List<Filter>, val mode: Mode = Mode.Any) {
    init {
        require(values.isNotEmpty() && values.all { it.kind == values[0].kind }) { "a clause of $values" }
    }

    constructor(value: Filter, mode: Mode = Mode.Any) : this(listOf(value), mode)

    val kind: Kind get() = values[0].kind
}

/** A value with the name it is shown by, qualified when two share a name ("Paris · Texas"). */
data class Pick(val value: Filter, val label: String)

/**
 * A clause read from the words [start] until [end] (exclusive), as the owner sees it.
 *
 * @property labels one per value of [clause]
 * @property key what declining the reading names
 * @property candidates everything the words name alike, when they name several (two Priyas, a person
 *   and a month), the likeliest first: what an [State.Undecided] chip asks the owner to choose from,
 *   and a picked one may be chosen from again
 * @property steppedFrom the place typed when the library has no photo of it and this is the region
 *   or country around it
 */
data class Chip(
    val clause: Clause,
    val labels: List<String>,
    val start: Int,
    val end: Int,
    val key: String,
    val state: State = State.Lit,
    val candidates: List<Pick> = emptyList(),
    val steppedFrom: String? = null,
) {
    enum class State {
        Lit,

        /** Read with a typo, or stepped up from a place. */
        Guessed,

        /**
         * The words name several things alike and none is picked: of one kind, the clause holds any
         * of them; a person and a month, the likelier.
         */
        Undecided,
    }
}

/**
 * @property text the words as typed
 * @property chosen clauses the owner set by hand: at most one of each kind holding values, and one
 *   excluding them
 * @property declined keys of readings the owner took back ([Chip.key]): those words stay words
 * @property picks the values the owner chose, of one kind, for words several things are called, by the
 *   words' key
 */
data class SearchRequest(
    val text: String,
    val chosen: List<Clause> = emptyList(),
    val declined: Set<String> = emptySet(),
    val picks: Map<String, List<Filter>> = emptyMap(),
) {
    init {
        val shapes = chosen.groupingBy { it.kind to (it.mode == Mode.None) }.eachCount()
        require(shapes.values.all { it == 1 }) { "two clauses of one kind and sense: $chosen" }
    }
}

/** Where a tier after the first begins in [SearchAnswer.items]. */
data class Section(val start: Int, val kind: Kind) {
    enum class Kind {
        /** A city's ring around it. */
        Nearby,

        /** The words searched as words, after a section of their own. */
        OtherMatches,
    }
}

/**
 * @property chips the clauses read from the words, in their order
 * @property words what the words left after their names were read
 * @property items item IDs, the snapshot the grid and the viewer read: tier by tier, each once
 * @property sections where the tiers after the first begin, when they need saying
 * @property declined the readings taken back that the words still hold: the rest are forgotten
 */
data class SearchAnswer(
    val chips: List<Chip>,
    val words: String,
    val items: List<String>,
    val sections: List<Section>,
    val status: PhotoStatus,
    val declined: Set<String> = emptySet(),
    val cost: SearchCost = SearchCost(),
) {
    /** Photo search couldn't load and nothing else answered: the app says so, not "nothing matches". */
    val cantLoad: Boolean
        get() = items.isEmpty() && (status as? PhotoStatus.Unavailable)?.why == PhotoSearch.Why.CantLoad
}

/**
 * Where a search's time went, for the log: [docs] writing changed items' documents, [vectors]
 * reading Photo search's vectors when they weren't kept, [encode] the text tower, [scoring] the
 * dot products; [scanned] rows read by the candidates scans.
 */
data class SearchCost(
    val vocabulary: Duration = Duration.ZERO,
    val reading: Duration = Duration.ZERO,
    val docs: Duration = Duration.ZERO,
    val scan: Duration = Duration.ZERO,
    val vectors: Duration = Duration.ZERO,
    val encode: Duration = Duration.ZERO,
    val scoring: Duration = Duration.ZERO,
    val scanned: Int = 0,
)

/** What Photo search made of a search. */
sealed interface PhotoStatus {
    /** No words for it to see. */
    data object NotAsked : PhotoStatus

    /** It ranked; [indexingLeft] photos have no vector yet. */
    data class Ready(val indexingLeft: Int) : PhotoStatus

    /** It didn't rank; names and filters still did. */
    data class Unavailable(val why: PhotoSearch.Why) : PhotoStatus
}

/** A name the words being typed may be heading for, with its photos; it replaces the text from [replaceFrom]. */
data class Suggestion(val pick: Pick, val photos: Long, val replaceFrom: Int)

/** Types overlap (a motion photo is also a photo), and each is decided from the catalog alone, with no download. */
enum class MediaType { Photo, Video, MotionPhoto, LivePhoto, Raw, Screenshot, Panorama }

/** [id]: a row of the catalog's `place`. */
data class PlaceCount(val id: String, val name: String, val count: Long)

/** A year with photos and [itemId], the one that stands for it. */
data class YearCover(val year: Int, val itemId: String)

/** [name] finds it; [maker] and [model] say it, [maker] null when its photos name none. */
data class CameraCount(val name: String, val count: Long, val maker: String? = null, val model: String = name)

/** The collections these clauses hold photos to. */
internal fun List<Clause>.collections(): Set<PhotoCollection> =
    filter {
        it.mode != Mode.None
    }.flatMap { it.values }.filterIsInstance<Filter.Collection>().mapTo(HashSet()) { it.collection }
