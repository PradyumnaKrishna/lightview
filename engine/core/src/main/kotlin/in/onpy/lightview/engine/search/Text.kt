// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.search

import java.text.Normalizer
import java.util.Locale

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
 * Every word in an item's text as it is matched: [fold]ed once for the whole text, a possessive and
 * other apostrophes gone ("Seth's" is "seth").
 */
private fun textKeys(text: String): List<String> =
    WORD.findAll(fold(text)).map { it.value.replace(POSSESSIVE, "").replace(APOSTROPHES, "") }.toList()

/**
 * An item's text as its FTS document: its [textKeys], each one token. FTS4's tokenizer would split
 * a word at a combining mark left by [fold] (other scripts' in file names) and fold differently
 * from it, so every character but a-z and 0-9 is written as 'þ' and its 4 hex digits: a word then
 * starts a document's token exactly when its key starts that token's key.
 */
internal fun docText(text: String): String = textKeys(text).joinToString(" ") { token(it) }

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
