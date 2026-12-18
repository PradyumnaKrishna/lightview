// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.identity

@JvmInline
value class DisplayName private constructor(val value: String) {
    companion object {
        const val MAX_LENGTH = 100

        fun parse(raw: String): DisplayName? =
            raw.trim().takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }?.let(::DisplayName)
    }
}
