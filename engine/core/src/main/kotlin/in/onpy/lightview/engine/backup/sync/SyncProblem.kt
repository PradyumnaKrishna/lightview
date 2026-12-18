// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.sync.space.DriveFull
import `in`.onpy.lightview.engine.source.SourceError

sealed interface SyncProblem {
    data class Unreachable(val error: SourceError) : SyncProblem {
        val passes: Boolean get() = error.passes
    }

    data object DriveFull : SyncProblem

    data object KeyChanged : SyncProblem

    data class Damaged(val files: Int) : SyncProblem

    data class Rollback(val device: String) : SyncProblem

    /** [device] is this one: another device wrote what only a newer build reads. */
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
