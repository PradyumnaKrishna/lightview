// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import java.io.Closeable
import java.nio.ByteBuffer
import java.time.Instant

/**
 * The only engine contract that touches cloud data. It deliberately has no write operations;
 * implementations must also open originals read-only so the restriction holds below it.
 */
interface MediaSource {
    /**
     * Walks the selected folder recursively and reports every file to [visit].
     *
     * A directory that cannot be listed is skipped and recorded rather than aborting
     * the walk, so one bad folder does not hide the rest of the library.
     *
     * @return [WalkResult.Complete] only if every directory was listed; callers must
     *   not treat files absent from an incomplete walk as missing.
     */
    suspend fun walk(visit: suspend (SourceEntry) -> Unit): WalkResult

    /**
     * Opens an original for positional reads.
     *
     * @throws SourceException when the file cannot be opened.
     */
    fun open(locator: String): SourceFile
}

/** One file reported by [MediaSource.walk]. */
data class SourceEntry(
    val locator: String,
    /** Survives renames; null when the source has none. */
    val remoteId: String?,
    val name: String,
    val parentPath: String,
    val size: Long,
    val modifiedAt: Instant,
    val mimeType: String?,
)

/** Outcome of a full [MediaSource.walk]. */
sealed interface WalkResult {
    data object Complete : WalkResult

    data class Incomplete(val failedDirs: List<String>, val cause: SourceError) : WalkResult
}

/** Failure classes a source reports distinctly, so the app can react to each. */
enum class SourceError { Offline, AuthExpired, PermissionRevoked, NotFound, Unknown }

class SourceException(val error: SourceError, message: String, cause: Throwable? = null) : Exception(message, cause)

/** Positional reads, because metadata often sits at both ends and crypt decrypts in independent 64 KiB chunks. */
interface SourceFile : Closeable {
    val size: Long

    /**
     * Reads up to `dst.remaining()` bytes starting at [position] into [dst].
     *
     * @return -1 at or past the end.
     */
    fun read(position: Long, dst: ByteBuffer): Int
}
