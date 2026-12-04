// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import java.time.Instant

/**
 * An item reports how it is now, so reading the same changes twice is harmless. A removal only
 * makes a file a suspect: only a complete walk may say a file is gone.
 */
interface ChangeFeed {
    fun cursor(): FeedCursor

    fun changesSince(cursor: String): Changes
}

sealed interface FeedCursor {
    data class At(val value: String) : FeedCursor

    /** A Drive shared drive, whose changes Drive keeps apart: walks only. */
    data object NoFeed : FeedCursor

    data class Failed(val error: SourceError) : FeedCursor
}

sealed interface Change {
    data class File(
        val locator: String,
        val name: String,
        val size: Long,
        val modifiedAt: Instant,
        val mimeType: String?,
        val parents: List<String>,
    ) : Change

    /** [dir]'s path is the folder's name alone. */
    data class Folder(val dir: SourceDir, val parents: List<String>) : Change

    /** Also a name that no longer decrypts. */
    data class Removed(val id: String) : Change
}

sealed interface Changes {
    data class Read(val changes: List<Change>, val cursor: String) : Changes

    data object Expired : Changes

    data class Failed(val error: SourceError) : Changes
}
