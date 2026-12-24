// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import java.time.Instant

/**
 * An item reports how it is now, so reading the same changes twice is harmless. A removal only
 * makes a file a suspect: only a complete listing (a walk, or the phone's every ID) may say a file
 * is gone, and only once a probe agrees.
 */
interface ChangeFeed {
    fun cursor(): FeedCursor

    fun changesSince(cursor: String): Changes
}

sealed interface FeedCursor {
    /** @property shared the root is someone else's, who shared it with the account. */
    data class At(val value: String, val shared: Boolean = false) : FeedCursor

    /** A source that tells no changes: walks only. */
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
    /** @property removed some file left since the cursor, which the feed can't name. */
    data class Read(val changes: List<Change>, val cursor: String, val removed: Boolean = false) : Changes

    data object Expired : Changes

    data class Failed(val error: SourceError) : Changes
}
