// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.source.SourceError

sealed interface SyncProblem {
    data class Unreachable(val error: SourceError) : SyncProblem {
        /** Whether it passes on its own (offline, rate limited), so a later try may work. */
        val passes: Boolean get() = error == SourceError.Offline || error == SourceError.RateLimited
    }

    data object DriveFull : SyncProblem

    data object KeyChanged : SyncProblem

    /** The passphrase was changed on another device: this phone still shows and backs up with the old one. */
    data object PassphraseChanged : SyncProblem

    data class Damaged(val files: Int) : SyncProblem

    data class Rollback(val device: String) : SyncProblem

    /**
     * Light View on [device] must be updated to keep backing up: an older build there would
     * download every pack, or (this device named) another device wrote what only a newer
     * build reads.
     */
    data class NeedsUpdate(val device: String) : SyncProblem

    /** [device] is null when the mark doesn't say, or there is no mark. */
    data class LibraryDeleted(val device: String?) : SyncProblem

    val stopsWrites: Boolean get() = this == KeyChanged || this is LibraryDeleted

    val wire: String
        get() =
            when (this) {
                is Unreachable -> "unreachable:${error.name}"
                DriveFull -> "driveFull"
                KeyChanged -> "keyChanged"
                PassphraseChanged -> "passphraseChanged"
                is Damaged -> "damaged:$files"
                is Rollback -> "rollback:$device"
                is NeedsUpdate -> "needsUpdate:$device"
                is LibraryDeleted -> "libraryDeleted:${device.orEmpty()}"
            }

    companion object {
        /** A problem this build doesn't know reads as unreachable for an unknown reason. */
        fun ofWire(text: String): SyncProblem {
            val detail = text.substringAfter(':', "")
            return when (text.substringBefore(':')) {
                "unreachable" -> {
                    Unreachable(SourceError.entries.firstOrNull { it.name == detail } ?: SourceError.Unknown)
                }

                "driveFull" -> {
                    DriveFull
                }

                "keyChanged" -> {
                    KeyChanged
                }

                "passphraseChanged" -> {
                    PassphraseChanged
                }

                "damaged" -> {
                    Damaged(detail.toIntOrNull() ?: 1)
                }

                "rollback" -> {
                    Rollback(detail)
                }

                "needsUpdate" -> {
                    NeedsUpdate(detail)
                }

                "libraryDeleted" -> {
                    LibraryDeleted(detail.ifEmpty { null })
                }

                else -> {
                    Unreachable(SourceError.Unknown)
                }
            }
        }
    }
}
