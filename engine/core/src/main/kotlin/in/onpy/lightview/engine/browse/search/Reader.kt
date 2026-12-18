// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import java.time.LocalDate

/**
 * What a reading is read against.
 *
 * @property home the phone's region, for which summer was the last one
 * @property declined keys of readings the owner took back: those words stay words
 * @property taken kinds already set by hand, which the words don't set again; but people, who add
 *   up: a person typed beside one chosen asks for both
 * @property picks the values the owner chose for words several things are called, by the words' key
 * @property gazetteer every place there is, asked only for words that look like a place the
 *   library has no photo of
 */
internal class ReadingContext(
    val vocabulary: Vocabulary,
    val today: LocalDate,
    val home: String? = null,
    val declined: Set<String> = emptySet(),
    val taken: Set<Kind> = emptySet(),
    val picks: Map<String, List<Filter>> = emptyMap(),
    val gazetteer: (() -> Gazetteer)? = null,
)

/**
 * What the words mean against a library.
 *
 * @property chips the clauses the words set, in their order
 * @property forNames the rest, without words that only joined a name read ("in" of "in Goa"), only
 *   ask for photos ("pics of") or are operators ("or", "not"): what names match
 * @property unsure a clause came from a word that is also a common word ("rose"), from a guess (a
 *   typo, a place stepped up) or from words that name things of two kinds ("june"), so the words are
 *   worth searching as words too
 * @property asWords when [unsure], the words searched as words, as names match them and the image
 *   model sees them: every typed word but the names it can only misread (a person, a place) read for
 *   sure, and what only joined them; null when not unsure or none is left
 * @property against words after "not", "without" or "except" that name nothing: the image model's
 *   score for them counts against a photo
 * @property declined the readings taken back that these words still hold, so they stay taken back
 * @property forRanking what the image model orders the photos the clauses hold by: [forNames] but
 *   names that fill no clause
 */
internal data class Reading(
    val chips: List<Chip>,
    val forNames: String,
    val unsure: Boolean,
    val asWords: String? = null,
    val against: String = "",
    val declined: Set<String> = emptySet(),
    val forRanking: String = forNames,
)

/**
 * What words at one place read as: [picks], values of one kind, held as [mode] says, taking [length]
 * tokens from [at]. [candidates] are everything the words name alike when they name several
 * ([Chip.candidates]); [guessed] when read with a typo or stepped up from [steppedFrom], the place
 * typed; [picked] when the owner chose among the candidates; [declined] when the owner took back
 * every reading here.
 */
internal data class Read(
    val picks: List<Pick>,
    val at: Int,
    val length: Int,
    val mode: Mode = Mode.Any,
    val guessed: Boolean = false,
    val candidates: List<Pick> = emptyList(),
    val wholePerson: Boolean = false,
    val picked: Boolean = false,
    val steppedFrom: String? = null,
) {
    val end get() = at + length
    val kind get() = picks.first().value.kind
    val undecided get() = candidates.isNotEmpty() && !picked

    /** Of two kinds, so the words may mean neither name: a person and a month. */
    val mixed get() = candidates.any { it.value.kind != kind }

    /** As read from token [first], a negation's, on. */
    fun from(first: Int, negated: Boolean) =
        copy(at = first, length = end - first, mode = if (negated) Mode.None else Mode.Any)
}

/** What the words at one place read as: a [Read], or only readings the owner took back, to skip until [end]. */
private sealed interface Found {
    data class Open(val read: Read) : Found

    data class Declined(val end: Int) : Found
}

/** What a typed token does in a reading; each token has one. */
private enum class Role {
    /** Left over: names match it, and the image model sees it. */
    Word,

    /** Part of a clause read. */
    Name,

    /** "or" or "and" joining two values of a clause, or the negation starting one. */
    Operator,

    /**
     * A name read but not applied (a second place, a kind set by hand): names match it; the image
     * model never sees it, as it would misread it.
     */
    NamedOnly,

    /** After a negation and naming nothing: the image model's score for it counts against a photo. */
    Excluded,

    /** A connector joining a name read to the rest ("in" of "seth in goa"): it goes with the name. */
    Joiner,

    /**
     * Says nothing of the photos: words that only ask for them ("show me pics of"), or a connector
     * joining a name read to one only named.
     */
    Filler,
}

/**
 * Reads typed words: at each place the longest reading, by one precedence (a person's whole name,
 * a date, a place, a camera, a type, part of a person's name); what is left are words. "or" between
 * two values of one kind makes one clause holding either ("and" too, but between people, who must
 * be together); "not", "no", "without" or "except" before a value makes a clause excluding it.
 * Pure apart from loading the gazetteer: the same words and context read the same.
 */
internal object Reader {
    fun read(text: String, context: ReadingContext): Reading {
        val tokens = tokens(text)
        val n = tokens.size
        val reads = ArrayList<Read>()
        val stillDeclined = HashSet<String>()
        val role = Array(n) { Role.Word }

        fun take(read: Read) {
            reads += read
            for (j in read.at until read.end) role[j] = Role.Name
        }

        var i = 0
        while (i < n) {
            // "not in goa": the negation reaches over connectors.
            var at = i
            if (tokens[i].key in NEGATIONS) {
                at = i + 1
                while (at < n && tokens[at].key in CONNECTORS) at++
            }
            val negated = at != i && at < n
            if (at == n) at = i
            val found = readAt(tokens, i, at, text, context)
            if (found is Found.Declined) {
                stillDeclined += tokens.key(at, found.end)
                i = found.end
                continue
            }
            if (found is Found.Open) {
                val read = found.read
                val values = read.picks.map { it.value }
                val kind = read.kind
                val last = reads.lastOrNull()
                val joiner = if (!negated && last != null && last.end == at - 1) tokens[at - 1].key else null
                // Words naming several alike stay a chip of their own, for the owner to choose among.
                val joins =
                    last != null && last.kind == kind && last.candidates.isEmpty() && read.candidates.isEmpty() &&
                        last.picks.none { it.value in values } &&
                        (joiner == "or" || (joiner == "and" && kind != Kind.Person))
                if (joins) {
                    reads[reads.lastIndex] =
                        last!!.copy(
                            picks = last.picks + read.picks,
                            length = read.end - last.at,
                            guessed = last.guessed || read.guessed,
                        )
                    role[at - 1] = Role.Operator
                    for (j in at until read.end) role[j] = Role.Name
                } else if (reads.none { r -> r.picks.any { it.value in values } } &&
                    (negated || kind == Kind.Person || free(kind, reads, context))
                ) {
                    take(read.from(i, negated))
                } else {
                    for (j in i until read.end) role[j] = Role.NamedOnly
                }
                i = read.end
                continue
            }
            val stepped =
                context.gazetteer
                    ?.takeIf { negated || free(Kind.Place, reads, context) }
                    ?.let { steppedUp(tokens, at, context, it) }
            if (stepped != null) {
                take(stepped.from(i, negated))
                i = stepped.end
                continue
            }
            if (negated && tokens[at].key !in NEGATIONS && tokens[i].key != "no") {
                for (j in i..at) role[j] = Role.Excluded
                i = at + 1
                continue
            }
            i++
        }

        // A clause taken back as a whole ("goa or kerala", "not screenshots") leaves its words.
        reads.removeAll { r ->
            val k = tokens.key(r.at, r.end)
            (k in context.declined && !r.picked).also { gone ->
                if (gone) {
                    stillDeclined += k
                    for (j in r.at until r.end) role[j] = Role.Word
                }
            }
        }
        for (r in reads) if (r.mode == Mode.None && tokens[r.at].key in NEGATIONS) role[r.at] = Role.Operator

        fun read(j: Int) = role[j] == Role.Name || role[j] == Role.Operator

        // Connectors beside a name read joined it to the rest ("seth in goa"): they go with it.
        fun touching(j: Int, step: Int): Int? {
            var k = j + step
            while (k in 0 until n && !read(k) && tokens[k].key in CONNECTORS) k += step
            return k.takeIf { it in 0 until n && read(it) }
        }
        for (j in 0 until n) {
            if (tokens[j].key !in CONNECTORS || (touching(j, 1) ?: touching(j, -1)) == null) continue
            when (role[j]) {
                Role.Word -> {
                    role[j] = Role.Joiner
                }

                Role.NamedOnly -> {
                    role[j] = Role.Filler
                }

                else -> {}
            }
        }
        // Words that only ask for photos go: "show me pics of", "goa photos"; "photo booth" and "dog
        // show" stay.
        var nextAsks = false
        for (j in tokens.indices.reversed()) {
            val next = tokens.getOrNull(j + 1)
            val beforeName = next == null || read(j + 1) || nextAsks || next.key in CONNECTORS
            val asks =
                (role[j] == Role.Word || role[j] == Role.NamedOnly) &&
                    when (tokens[j].key) {
                        "my", "me" -> true
                        "show" -> next != null && nextAsks
                        in PHOTO_WORDS -> beforeName
                        else -> false
                    }
            if (asks) role[j] = Role.Filler
            nextAsks = asks
        }

        val whole = tokens.key(0, n)
        val unsure =
            reads.filter { r ->
                val words = tokens.key(r.at, r.end)
                r.mode != Mode.None && !r.picked &&
                    (
                        r.guessed || r.mixed ||
                            (words in COMMON_WORDS && words != whole && tokens.key(r.at - 1) !in JOINING)
                    )
            }
        val owner = arrayOfNulls<Read>(n)
        for (r in reads) for (j in r.at until r.end) owner[j] = r

        // What the image model reads as something else: a person, a place or a camera read for sure,
        // and whatever is excluded.
        fun hidden(r: Read) = r.mode == Mode.None || (r.kind != Kind.Dates && r.kind != Kind.Type && r !in unsure)

        fun shown(j: Int) = role[j] == Role.Name && !hidden(owner[j]!!)

        fun toModel(j: Int) =
            when (role[j]) {
                Role.Word -> true
                Role.Name -> shown(j)
                Role.Joiner -> listOfNotNull(touching(j, -1), touching(j, 1)).any(::shown)
                Role.Operator, Role.NamedOnly, Role.Excluded, Role.Filler -> false
            }

        fun join(keep: (Int) -> Boolean) = tokens.indices.filter(keep).joinToString(" ") { tokens[it].raw }
        val chips =
            reads.map { r ->
                Chip(
                    Clause(r.picks.map { it.value }, r.mode),
                    r.picks.map { it.label },
                    tokens[r.at].start,
                    tokens[r.end - 1].end,
                    tokens.key(r.at, r.end),
                    when {
                        r.undecided -> Chip.State.Undecided
                        r.guessed -> Chip.State.Guessed
                        else -> Chip.State.Lit
                    },
                    r.candidates,
                    r.steppedFrom,
                )
            }
        return Reading(
            chips = chips,
            forNames = join { role[it] == Role.Word || role[it] == Role.NamedOnly },
            unsure = unsure.isNotEmpty(),
            asWords = join(::toModel).takeIf { unsure.isNotEmpty() && it.isNotBlank() },
            against =
                join {
                    role[it] == Role.Excluded && tokens[it].key !in NEGATIONS && tokens[it].key !in CONNECTORS
                },
            declined = stillDeclined,
            forRanking = join { role[it] == Role.Word },
        )
    }

    /** Whether words may set [kind]: not set by hand, nor already read. */
    private fun free(kind: Kind, reads: List<Read>, context: ReadingContext) =
        kind !in context.taken && reads.none { it.kind == kind && it.mode != Mode.None }

    /**
     * The reading at [at], [first] being where a negation before it starts: a name or a date, the
     * longer when both; of one length, undecided between them, held meanwhile as a person's whole
     * name before a date and a date before any other name ("june" is a month and June). After "in",
     * "during" or "since" the date is meant. Words taken back stay words unless the owner picked a
     * reading of them, which then holds of whichever kind.
     */
    private fun readAt(tokens: List<Token>, first: Int, at: Int, text: String, context: ReadingContext): Found? {
        val date =
            dateWords(tokens, at, context.today, context.home)?.let { d ->
                Read(
                    listOf(Pick(d.filter, text.substring(tokens[at].start, tokens[at + d.length - 1].end))),
                    at,
                    d.length,
                )
            }
        val name =
            (context.vocabulary.exact(tokens, at) ?: context.vocabulary.near(tokens, at))?.takeUnless {
                // A one-word name needs 3 letters and can't be a connector; "La Paz" and "Ho Chi Minh" can.
                it.length == 1 && (tokens[at].key in CONNECTORS || tokens[at].key.length <= 2)
            }
        val readings = listOfNotNull(date, name)
        val open = readings.filter { tokens.key(at, it.end).let { k -> k !in context.declined || k in context.picks } }
        if (open.isEmpty()) return readings.maxOfOrNull { it.end }?.let(Found::Declined)
        val read =
            if (open.size == 1 || date!!.length != name!!.length) {
                open.maxBy { it.length }
            } else {
                when {
                    tokens.key(at - 1) in DATE_LEADS -> date
                    name.wholePerson -> name.copy(candidates = name.picks + date.picks)
                    else -> date.copy(candidates = date.picks + name.picks)
                }
            }
        val chosen = context.picks[tokens.key(first, read.end)] ?: return Found.Open(read)
        val picked = read.candidates.filter { it.value in chosen }
        if (picked.isEmpty() || picked.any { it.value.kind != picked[0].value.kind }) return Found.Open(read)
        return Found.Open(read.copy(picks = picked, guessed = false, picked = true))
    }

    /**
     * A place the library has no photo of, named at [at], stepped up to its region or else its
     * country when the library has photos there. Of places one name spells, the one whose region
     * holds photos comes before one whose country does, then the most populous: "hampi" is
     * Karnataka's when the library has photos there ([Gazetteer.Known.stepUps]). Only words that
     * look like a place are tried: after one of [PLACE_PREPOSITIONS], or a whole search of two words
     * or more, so "mango" or "reading a book" never become a country. A typo is allowed only in a
     * name of two words or more ("ho chin min").
     */
    private fun steppedUp(tokens: List<Token>, at: Int, context: ReadingContext, gazetteer: () -> Gazetteer): Read? {
        val afterPreposition = tokens.key(at - 1) in PLACE_PREPOSITIONS
        val vocabulary = context.vocabulary
        for (length in minOf(4, tokens.size - at) downTo 1) {
            if (!afterPreposition && !(at == 0 && length == tokens.size && length >= 2)) continue
            val span = tokens.subList(at, at + length)
            if (span.any { it.key in CONNECTORS }) continue
            val key = tokens.key(at, at + length)
            if (key in context.declined || (length == 1 && (key in COMMON_WORDS || key.length <= 2))) continue
            var best: Read? = null
            var bestStep = Int.MAX_VALUE
            for (known in gazetteer().find(span.map { it.key }, typos = length >= 2)) {
                val steps = known.stepUps
                val step = steps.indexOfFirst { vocabulary.pick(Filter.Place(it)) != null }
                if (step < 0 || step >= bestStep) continue
                bestStep = step
                best =
                    Read(
                        listOf(vocabulary.pick(Filter.Place(steps[step]))!!),
                        at,
                        length,
                        guessed = true,
                        steppedFrom = known.name.takeIf { steps[step] != steps[0] },
                    )
            }
            if (best != null) return best
        }
        return null
    }
}
