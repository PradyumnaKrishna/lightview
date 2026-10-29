// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.source

import android.util.Log
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.WalkResult
import `in`.onpy.lightview.rcbridge.Rcbridge
import java.nio.ByteBuffer
import java.time.Instant

/**
 * A library folder read directly through rclone (the `rcbridge` Go library), with no
 * RSAF: [root] is an rclone path such as `gcrypt:Photos`. Locators are paths below the
 * root, as RSAF's are, so identity is path-based.
 *
 * Read-only by construction: the bridge offers only listing and reading.
 *
 * Bridge errors arrive as exceptions whose message starts with their kind (see
 * `classified` in rcbridge.go): `notFound:` → [SourceError.NotFound], `auth:` →
 * [SourceError.AuthExpired], `offline:` → [SourceError.Offline], anything else →
 * [SourceError.Unknown] while listing and [SourceError.ReadFailed] while reading.
 *
 * The config must have been loaded into the bridge first (see `Rclone`).
 */
internal class RcloneSource(private val root: String) : MediaSource {
    override suspend fun walk(visit: suspend (SourceEntry) -> Unit): WalkResult {
        val failed = mutableListOf<String>()
        var cause: SourceError? = null
        val pending = ArrayDeque(listOf(""))
        while (pending.isNotEmpty()) {
            val dir = pending.removeFirst()
            val entries =
                try {
                    Rcbridge.list(root, dir)
                } catch (e: Exception) {
                    Log.w(TAG, "Listing $root/$dir failed: ${e.message}")
                    val error = classify(e, otherwise = SourceError.Unknown)
                    // Without access, no other folder will list either.
                    if (!error.perFile && error != SourceError.Unknown) {
                        return WalkResult.Incomplete(failed + dir + pending, error)
                    }
                    failed += dir
                    cause = cause ?: error
                    continue
                }
            for (i in 0L until entries.size()) {
                val entry = entries.get(i)
                val path = if (dir.isEmpty()) entry.name else "$dir/${entry.name}"
                if (entry.isDir) {
                    pending += path
                } else {
                    visit(
                        SourceEntry(
                            locator = path,
                            remoteId = null,
                            name = entry.name,
                            parentPath = dir,
                            size = entry.size,
                            modifiedAt = Instant.ofEpochMilli(entry.modifiedMillis),
                            mimeType = null,
                        ),
                    )
                }
            }
        }
        return if (failed.isEmpty()) {
            WalkResult.Complete
        } else {
            WalkResult.Incomplete(
                failed,
                cause ?: SourceError.Unknown,
            )
        }
    }

    /** Lists the root once: null when it lists, otherwise why not. */
    fun probe(): SourceError? =
        try {
            Rcbridge.list(root, "")
            null
        } catch (e: Exception) {
            // The user sees only "could not be listed"; the log keeps rclone's reason.
            Log.w(TAG, "Listing $root failed: ${e.message}")
            classify(e, otherwise = SourceError.Unknown)
        }

    override fun open(locator: String): SourceFile {
        val file =
            try {
                Rcbridge.open(root, locator)
            } catch (e: Exception) {
                throw SourceException(
                    classify(e, otherwise = SourceError.Unknown),
                    "Cannot open $locator: ${e.message}",
                    e,
                )
            }
        return BridgeFile(file, locator)
    }

    private class BridgeFile(private val file: in.onpy.lightview.rcbridge.File, private val locator: String) : SourceFile {
        override val size: Long = file.size()

        override fun read(position: Long, dst: ByteBuffer): Int {
            if (position >= size) return -1
            val buffer = ByteArray(minOf(dst.remaining().toLong(), size - position).toInt())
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
            if (n <= 0) return -1
            dst.put(buffer, 0, n)
            return n
        }

        override fun close() {
            file.close()
        }
    }

    private companion object {
        const val TAG = "LightViewRclone"

        fun classify(e: Exception, otherwise: SourceError): SourceError =
            when (e.message?.substringBefore(':')) {
                "notFound" -> SourceError.NotFound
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
    override suspend fun walk(visit: suspend (SourceEntry) -> Unit): WalkResult =
        WalkResult.Incomplete(listOf(""), SourceError.PermissionRevoked)

    override fun open(locator: String): SourceFile =
        throw SourceException(SourceError.PermissionRevoked, "The rclone config is gone; import it again")
}
