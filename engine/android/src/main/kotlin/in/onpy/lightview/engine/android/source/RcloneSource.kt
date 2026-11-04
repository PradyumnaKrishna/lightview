// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.source

import android.util.Log
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.rcbridge.Rcbridge
import java.nio.ByteBuffer
import java.time.Instant

/**
 * A library folder read directly through rclone (the `rcbridge` Go library), with no
 * RSAF: [remotePath] is an rclone path such as `gcrypt:Photos`. Locators are paths below the
 * root, as RSAF's are, so identity is path-based.
 *
 * Read-only by construction: the bridge offers only listing and reading. Its files
 * report the bytes they received, crypt blocks and all, so metering counts those.
 *
 * Bridge errors arrive as exceptions whose message starts with their kind (see
 * `classified` in rcbridge.go): `notFound:` → [SourceError.NotFound], `auth:` →
 * [SourceError.AuthExpired], `offline:` → [SourceError.Offline], `rateLimited:` →
 * [SourceError.RateLimited], anything else →
 * [SourceError.Unknown] while listing and [SourceError.ReadFailed] while reading.
 *
 * The config must have been loaded into the bridge first (see `Rclone`).
 */
internal class RcloneSource(private val remotePath: String) : MediaSource {
    override val root = SourceDir(id = "", path = "")

    override fun list(dir: SourceDir): Listing {
        val entries =
            try {
                Rcbridge.list(remotePath, dir.path)
            } catch (e: Exception) {
                // The user sees only "could not be listed"; the log keeps rclone's reason.
                Log.w(TAG, "Listing $remotePath/${dir.path} failed: ${e.message}")
                return Listing.Failed(classify(e, otherwise = SourceError.Unknown))
            }
        val files = mutableListOf<SourceEntry>()
        val dirs = mutableListOf<SourceDir>()
        for (i in 0L until entries.size()) {
            val entry = entries.get(i)
            val path = if (dir.path.isEmpty()) entry.name else "${dir.path}/${entry.name}"
            if (entry.isDir) {
                dirs += SourceDir(id = path, path = path)
            } else {
                files +=
                    SourceEntry(
                        locator = path,
                        remoteId = null,
                        name = entry.name,
                        parentPath = dir.path,
                        size = entry.size,
                        modifiedAt = Instant.ofEpochMilli(entry.modifiedMillis),
                        mimeType = null,
                    )
            }
        }
        return Listing.Listed(files, dirs)
    }

    override fun open(locator: String, pattern: ReadPattern): SourceFile {
        val file =
            try {
                // Read-ahead only for sequential reads; range reads fetch just their bytes.
                Rcbridge.open(remotePath, locator, pattern == ReadPattern.Sequential)
            } catch (e: Exception) {
                throw SourceException(
                    classify(e, otherwise = SourceError.Unknown),
                    "Cannot open $locator: ${e.message}",
                    e,
                )
            }
        return BridgeFile(file, locator)
    }

    override fun probe(locator: String): Presence =
        try {
            Rcbridge.stat(remotePath, locator)
            Presence.Present
        } catch (e: Exception) {
            when (val error = classify(e, otherwise = SourceError.Unknown)) {
                SourceError.NotFound -> Presence.Gone
                else -> Presence.Unknown(error)
            }
        }

    private class BridgeFile(private val file: `in`.onpy.lightview.rcbridge.File, private val locator: String) :
        SourceFile {
        override val size: Long = file.size()

        override val bytesReceived: Long get() = file.received()

        /**
         * Reads into [dst]. The bridge reads into a whole array, so a read filling a
         * fresh heap buffer (as whole-file reads do) goes straight into its array;
         * anything else goes through a copy of at most [MAX_COPY_BYTES], so a large
         * read never needs its size twice over in memory.
         */
        override fun read(position: Long, dst: ByteBuffer): Int {
            if (position >= size) return -1
            val wanted = minOf(dst.remaining().toLong(), size - position).toInt()
            val direct =
                dst.hasArray() && dst.arrayOffset() == 0 && dst.position() == 0 && dst.array().size == wanted
            val buffer = if (direct) dst.array() else ByteArray(minOf(wanted, MAX_COPY_BYTES))
            val n =
                try {
                    file.readAt(buffer, position).toInt()
                } catch (e: Exception) {
                    throw SourceException(
                        classify(e, otherwise = SourceError.ReadFailed),
                        "Reading $locator failed: ${e.message}",
                        e,
                    )
                }
            // Nothing before the listed end: the stream was cut short (or the file shrank,
            // which the next walk finds). Never hand a decoder half a file as if whole.
            if (n <= 0) throw SourceException(SourceError.ReadFailed, "$locator ended at $position of $size bytes")
            if (direct) dst.position(n) else dst.put(buffer, 0, n)
            return n
        }

        override fun close() {
            file.close()
        }
    }

    private companion object {
        const val TAG = "LightViewRclone"

        /** Largest read copied through a temporary array; larger ones are split. */
        const val MAX_COPY_BYTES = 1 shl 20

        fun classify(e: Exception, otherwise: SourceError): SourceError =
            when (e.message?.substringBefore(':')) {
                "notFound" -> SourceError.NotFound
                "rateLimited" -> SourceError.RateLimited
                "auth" -> SourceError.AuthExpired
                "offline" -> SourceError.Offline
                else -> otherwise
            }
    }
}

/**
 * An rclone folder whose config is gone (removed, or the app's data cleared): it
 * reports lost access, as a revoked RSAF grant does, so the folder asks to be set up again.
 */
internal object MissingConfigSource : MediaSource {
    override val root = SourceDir(id = "", path = "")

    override fun list(dir: SourceDir): Listing = Listing.Failed(SourceError.PermissionRevoked)

    override fun open(locator: String, pattern: ReadPattern): SourceFile =
        throw SourceException(SourceError.PermissionRevoked, "The rclone config is gone; import it again")

    override fun probe(locator: String): Presence = Presence.Unknown(SourceError.PermissionRevoked)
}
