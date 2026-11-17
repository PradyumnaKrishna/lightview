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
}
