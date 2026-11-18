// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.source.SourceError
import java.time.Instant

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

    /**
     * The library's data in Drive was deleted ([Deletion]) from [device] at [at] (null when the
     * mark doesn't say): this device writes nothing to it again, and its choices stay. Turning
     * sync on again starts or joins another library.
     */
    data class LibraryDeleted(val device: String?, val at: Instant?) : SyncProblem

    /**
     * The library's data is gone from Drive, with no mark saying it was deleted: nothing is
     * put back or written from here. Turning sync on again starts or joins another library.
     */
    data object LibraryGone : SyncProblem

    /** Whether this device may write nothing to the library it holds: its key or the library is gone. */
    val stopsWrites: Boolean get() = this == KeyChanged || this is LibraryDeleted || this == LibraryGone
}
