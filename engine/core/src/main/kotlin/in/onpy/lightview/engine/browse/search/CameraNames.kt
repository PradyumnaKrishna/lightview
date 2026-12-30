// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search

/**
 * A camera's maker as people know it, from what its photos say: the first word, however it is written ("SONY",
 * "NIKON CORPORATION", "samsung"). Null when they don't.
 */
internal fun makerOf(make: String?): String? {
    val word = firstWord(make) ?: return null
    return MAKERS[word.lowercase()] ?: when {
        word.length <= INITIALS -> word.uppercase()
        word == word.uppercase() || word == word.lowercase() -> word.lowercase().replaceFirstChar(Char::uppercase)
        else -> word
    }
}

/** A camera's model without its maker ("Canon EOS 80D" as "EOS 80D"); null when its photos name none. */
internal fun modelOf(make: String?, model: String?): String? {
    val name = model?.trim().orEmpty()
    val word = firstWord(make)
    val bare = if (word != null && name.startsWith("$word ", ignoreCase = true)) name.drop(word.length).trim() else name
    return bare.ifEmpty { null }
}

private fun firstWord(make: String?): String? =
    make
        ?.trim()
        ?.split(' ', ',')
        ?.first()
        ?.ifEmpty { null }

/** A maker's name this short is its initials: HTC, LG, ZTE. */
private const val INITIALS = 3

/** Makers their photos call by another word than their name. */
private val MAKERS =
    mapOf(
        "eastman" to "Kodak",
        "fuji" to "Fujifilm",
        "hewlett-packard" to "HP",
        "lge" to "LG",
        "research" to "BlackBerry",
    )
