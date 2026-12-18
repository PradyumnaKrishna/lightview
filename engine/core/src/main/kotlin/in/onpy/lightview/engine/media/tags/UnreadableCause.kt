// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.media.tags

/** Classified from the kept reason text, as every extractor version so far wrote it. */
enum class UnreadableCause {
    HeadersTooLarge,

    UnknownFormat,

    Damaged,
    ;

    companion object {
        fun of(reason: String): UnreadableCause =
            when {
                reason.startsWith(TagReader.HEADERS_TOO_LARGE) -> HeadersTooLarge
                reason.endsWith(UNKNOWN_FORMAT) -> UnknownFormat
                else -> Damaged
            }

        private const val UNKNOWN_FORMAT = "File format could not be determined"
    }
}
