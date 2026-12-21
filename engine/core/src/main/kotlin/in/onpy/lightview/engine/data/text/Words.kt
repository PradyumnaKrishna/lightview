// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.text

import java.text.Normalizer
import java.util.Locale

private val ACCENTS = Regex("[\\u0300-\\u036f]")
internal val POSSESSIVE = Regex("['’]s$")
internal val APOSTROPHES = Regex("['’]")

/** Case folded and Latin accents dropped: "São" is "sao", "Köln" is "koln". */
internal fun fold(text: String): String =
    Normalizer
        .normalize(Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(ACCENTS, "")
        .let { Normalizer.normalize(it, Normalizer.Form.NFC) }

/**
 * The form names and words are compared in: [fold]ed, a possessive and other apostrophes gone
 * ("Seth's" is "seth", "bengalūru" is "bengaluru").
 */
internal fun matchKey(word: String): String = fold(word).replace(POSSESSIVE, "").replace(APOSTROPHES, "")
