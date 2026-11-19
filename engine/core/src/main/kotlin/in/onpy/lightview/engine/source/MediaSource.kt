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
    val root: SourceDir

    /**
     * Blocks on the network. `complete` is false when some entries were described too poorly to
     * report, so nothing in that folder is marked missing.
     */
    fun list(dir: SourceDir): Listing

    fun open(locator: String, pattern: ReadPattern = ReadPattern.Ranges): SourceFile

    /** Blocks on the network. Never answers from an earlier listing: it decides whether a file is hidden. */
    fun probe(locator: String): Presence
}

enum class ReadPattern {
    Ranges,

    Sequential,
}

sealed interface Presence {
    data object Present : Presence

    data object Gone : Presence

    data class Unknown(val error: SourceError) : Presence
}

/** [path] is `""` for the root. */
data class SourceDir(val id: String, val path: String) {
    /** A crypt folder's handle adds the inner path on further lines. */
    val folderId: String get() = id.substringBefore('\n')
}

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

sealed interface Listing {
    data class Listed(val files: List<SourceEntry>, val dirs: List<SourceDir>, val complete: Boolean = true) : Listing

    data class Failed(val error: SourceError) : Listing
}

/** Tells a failing file from a failing source; null when the source answers. Blocks on the network. */
fun MediaSource.check(): SourceError? = (list(root) as? Listing.Failed)?.error

/** @property passes true when a later try may work without the user. */
enum class SourceError(val perFile: Boolean, val passes: Boolean = false) {
    Offline(perFile = false, passes = true),
    AuthExpired(perFile = false),
    PermissionRevoked(perFile = false),

    Unknown(perFile = false),

    RateLimited(perFile = false, passes = true),

    Unavailable(perFile = false, passes = true),

    NotFound(perFile = true),

    Changed(perFile = true),

    ReadFailed(perFile = true),

    /** Damaged, or not encrypted with this remote's keys. */
    Corrupt(perFile = true),

    KeyMismatch(perFile = false),
    ;

    companion object {
        /** One written by a newer build reads as [Unknown]. */
        fun of(name: String): SourceError = entries.firstOrNull { it.name == name } ?: Unknown
    }
}

class SourceException(val error: SourceError, message: String, cause: Throwable? = null) : Exception(message, cause)

/** Positional reads, because metadata often sits at both ends and crypt decrypts in independent 64 KiB chunks. */
interface SourceFile : Closeable {
    val size: Long

    /** Can exceed the bytes read (whole encrypted blocks); null when the source cannot tell. */
    val bytesReceived: Long? get() = null

    /**
     * A read that receives nothing for the stall limit fails with [SourceError.ReadFailed], the file's own.
     *
     * @return -1 at or past the end.
     */
    fun read(position: Long, dst: ByteBuffer): Int
}
