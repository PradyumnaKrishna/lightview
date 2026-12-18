// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import java.text.Normalizer
import java.util.Locale

/**
 * A word as typed, at [start] until [end] (exclusive) in the text, and its [key] for matching;
 * [gapBefore] is what separates it from the word before ("_" in "img_2023").
 */
internal data class Token(val raw: String, val key: String, val start: Int, val end: Int, val gapBefore: String)

/** The keys of tokens [from] until [until], space-separated; "" for any past either end. */
internal fun List<Token>.key(from: Int, until: Int = from + 1): String =
    if (from < 0 || until > size) "" else subList(from, until).joinToString(" ") { it.key }

// Combining marks belong to their letter, as in an accent typed after it ("Sa\u0303o").
private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+(?:['’][\\p{L}\\p{M}\\p{N}]+)*")
private val ACCENTS = Regex("[\\u0300-\\u036f]")
private val POSSESSIVE = Regex("['’]s$")
private val APOSTROPHES = Regex("['’]")

/** Case folded and Latin accents dropped: "São" is "sao", "Köln" is "koln". */
private fun fold(text: String): String =
    Normalizer
        .normalize(Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(ACCENTS, "")
        .let { Normalizer.normalize(it, Normalizer.Form.NFC) }

/**
 * The form names and words are compared in: [fold]ed, a possessive and other apostrophes gone
 * ("Seth's" is "seth", "bengalūru" is "bengaluru").
 */
internal fun matchKey(word: String): String = fold(word).replace(POSSESSIVE, "").replace(APOSTROPHES, "")

/** The [matchKey]s of every word in an item's text, folded once for the whole text. */
private fun textKeys(text: String): List<String> =
    WORD.findAll(fold(text)).map { it.value.replace(POSSESSIVE, "").replace(APOSTROPHES, "") }.toList()

/**
 * An item's text as its FTS document: its [matchKey]s, each one token. FTS4's tokenizer would split
 * a word at a combining mark left by [fold] (other scripts' in file names) and fold differently
 * from it, so every character but a-z and 0-9 is written as 'þ' and its 4 hex digits: a word then
 * starts a document's token exactly when its key starts that token's key.
 */
internal fun docText(text: String): String = textKeys(text).joinToString(" ") { token(it) }

/**
 * The FTS4 query for items whose text has a word starting with each of [words]' ("berl" finds
 * Berlin, and "in" doesn't); null when [words] has none, which every item holds.
 */
internal fun docQuery(words: String): String? =
    textKeys(words).takeIf { it.isNotEmpty() }?.joinToString(" ") { "\"${token(it)}*\"" }

private fun token(key: String): String =
    buildString(key.length) {
        for (c in key) {
            if (c in 'a'..'z' || c in '0'..'9') {
                append(c)
            } else {
                append('þ')
                for (shift in 12 downTo 0 step 4) append(HEX[(c.code shr shift) and 0xf])
            }
        }
    }

private const val HEX = "0123456789abcdef"

internal fun tokens(text: String): List<Token> {
    var end = 0
    return WORD
        .findAll(text)
        .map {
            Token(
                it.value.lowercase(Locale.ROOT),
                matchKey(it.value),
                it.range.first,
                it.range.last + 1,
                text.substring(end, it.range.first),
            ).also { token -> end = token.end }
        }.toList()
}

/** The keys of a name's words: "New Delhi" is ["new", "delhi"]. */
internal fun nameKeys(name: String): List<String> = tokens(name).map { it.key }

/**
 * Damerau-Levenshtein distance, stopping early once past [limit] (then any value above it).
 */
internal fun editDistance(a: String, b: String, limit: Int): Int {
    if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
    var before = IntArray(b.length + 1)
    var previous = IntArray(b.length + 1) { it }
    var current = IntArray(b.length + 1)
    for (i in 1..a.length) {
        current[0] = i
        var best = current[0]
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            var d = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d = minOf(d, before[j - 2] + 1)
            current[j] = d
            best = minOf(best, d)
        }
        if (best > limit) return limit + 1
        val oldest = before
        before = previous
        previous = current
        current = oldest
    }
    return previous[b.length]
}

/** Edits a typed name may be off by: none up to 3 letters, 1 up to 7, then 2. */
internal fun typosAllowed(length: Int) =
    when {
        length <= 3 -> 0
        length <= 7 -> 1
        else -> 2
    }

/** Words that join others and are never a name themselves. */
internal val CONNECTORS =
    setOf("in", "at", "from", "with", "and", "of", "near", "on", "during", "the", "a", "an", "by", "around", "to")

/** Words for photos themselves: only asking for them before a name or at the end ("pics of Seth"). */
internal val PHOTO_WORDS = setOf("photo", "photos", "pic", "pics", "picture", "pictures", "image", "images")

/**
 * Words that are also people's or places' names. Filled from one of these, a reading is unsure,
 * so the words are searched as words too ("rose" finds Rose and roses); a typo never reaches a
 * name from one, and no place's other name is one.
 */
internal val COMMON_WORDS =
    setOf(
        "airport",
        "amber",
        "angel",
        "april",
        "art",
        "august",
        "autumn",
        "baker",
        "bath",
        "bay",
        "beach",
        "bill",
        "bird",
        "black",
        "blue",
        "bridge",
        "brook",
        "brown",
        "bush",
        "candy",
        "cave",
        "cherry",
        "church",
        "city",
        "cook",
        "crystal",
        "daisy",
        "dawn",
        "desert",
        "faith",
        "falls",
        "farm",
        "field",
        "fisher",
        "forest",
        "fort",
        "fox",
        "frank",
        "garden",
        "gold",
        "grace",
        "gray",
        "green",
        "grey",
        "guy",
        "harbour",
        "hazel",
        "hill",
        "hills",
        "holly",
        "home",
        "hope",
        "hunter",
        "iris",
        "island",
        "ivy",
        "jack",
        "jade",
        "jasmine",
        "joy",
        "june",
        "king",
        "lake",
        "lily",
        "little",
        "long",
        "love",
        "mark",
        "market",
        "may",
        "melody",
        "mobile",
        "mountain",
        "museum",
        "nice",
        "ocean",
        "office",
        "olive",
        "palace",
        "park",
        "pat",
        "pearl",
        "penny",
        "port",
        "rain",
        "raw",
        "reading",
        "red",
        "rice",
        "river",
        "road",
        "robin",
        "rocky",
        "rose",
        "ruby",
        "rusty",
        "sage",
        "sandy",
        "school",
        "sea",
        "silver",
        "sky",
        "snow",
        "station",
        "stone",
        "street",
        "summer",
        "sunny",
        "sunrise",
        "sunset",
        "temple",
        "tower",
        "valley",
        "victory",
        "village",
        "water",
        "waterfall",
        "white",
        "will",
        "winter",
        "wolf",
        "wood",
        "young",
        "zoo",
    )

/** Words that put a place after them. */
internal val PLACE_PREPOSITIONS = setOf("in", "at", "from", "near", "to", "around")

/** Before these, a month or season that is also a person's name is the date. */
internal val DATE_LEADS = setOf("in", "during", "since")

/** Words that put a name after them; an article ("a robin") puts a thing. */
internal val JOINING = CONNECTORS - setOf("of", "the", "a", "an", "to")

/** Words that exclude what follows: "not screenshots", "without mom". "no" only before a name. */
internal val NEGATIONS = setOf("not", "no", "without", "except")
