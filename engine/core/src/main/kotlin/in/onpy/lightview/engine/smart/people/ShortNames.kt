// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.data.text.matchKey

/**
 * What each of [names], the visible named people's, is shown as where space is short: its first
 * word, and only when another name starts with the same word, its last word's initial ("Priya S.",
 * "Priya N."), or its whole last word when the initials clash too. A name of one word stays whole,
 * and names the same are shown the same: their faces tell them apart. Words are never reordered, as
 * which is the family name isn't known.
 */
internal fun shortNames(names: Collection<String>): Map<String, String> {
    val split = names.associateWith { it.trim().split(SPACES) }

    fun key(words: List<String>) = words.joinToString(" ") { matchKey(it) }

    fun initial(words: List<String>) = words.last().let { it.substring(0, it.offsetByCodePoints(0, 1)) }
    val shown = HashMap<String, String>(split.size)
    for (namesakes in split.entries.groupBy { matchKey(it.value.first()) }.values) {
        val distinct = namesakes.map { it.value }.distinctBy(::key)
        for ((name, words) in namesakes) {
            val others = distinct.filter { it.size > 1 && key(it) != key(words) }
            val first = words.first()

            fun clashes(part: (List<String>) -> String) = others.any { matchKey(part(it)) == matchKey(part(words)) }
            shown[name] =
                when {
                    words.size == 1 -> name.trim()
                    distinct.size == 1 -> first
                    !clashes(::initial) -> "$first ${initial(words)}."
                    !clashes { it.last() } -> "$first ${words.last()}"
                    else -> name.trim()
                }
        }
    }
    return shown
}

private val SPACES = Regex("\\s+")
