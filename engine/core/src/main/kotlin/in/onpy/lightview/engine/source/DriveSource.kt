// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.time.Instant

/** Access tokens for Drive, from the user's sign-in (Android) or a fake (tests). */
interface TokenProvider {
    /** A current access token, or null when the user must sign in again. */
    fun token(): String?

    /** The next [token] fetches a new one. */
    fun invalidate(token: String)
}

/**
 * One Drive folder, read through the Drive REST API (v3) with GET requests only: it can
 * list, read byte ranges and check that a file exists, and nothing else. Locators are
 * Drive file IDs, so a moved or renamed file keeps its locator.
 *
 * Every failure is classified here, once: no network is [SourceError.Offline], 401 is
 * [SourceError.AuthExpired], 403 for rate or quota reasons and 429 are
 * [SourceError.RateLimited], other 403s [SourceError.PermissionRevoked], 404
 * [SourceError.NotFound], and the rest [SourceError.Unknown].
 *
 * @param folderId the library folder.
 * @param api Drive's API root; tests point it at a fake server.
 */
class DriveSource(
    folderId: String,
    private val tokens: TokenProvider,
    private val api: String = "https://www.googleapis.com/drive/v3",
) : MediaSource {
    override val root = SourceDir(folderId, "")

    override fun list(dir: SourceDir): Listing = listing(dir, foldersOnly = false)

    /**
     * The subfolders of Drive folder [id], as [Listing.Listed] dirs whose path is the
     * folder's name; no files. Shortcuts to folders count, as their targets, as rclone
     * follows them. For browsing, where listing every file would be waste.
     */
    fun folders(id: String): Listing =
        when (val listing = listing(SourceDir(id, ""), foldersOnly = true)) {
            is Listing.Listed -> listing.copy(files = emptyList())
            is Listing.Failed -> listing
        }

    private fun listing(dir: SourceDir, foldersOnly: Boolean): Listing {
        val files = mutableListOf<SourceEntry>()
        val dirs = mutableListOf<SourceDir>()
        var complete = true
        var page: String? = null
        do {
            val query =
                "q=" +
                    encode(
                        "'${dir.id}' in parents and trashed = false" +
                            if (foldersOnly) " and (mimeType = '$FOLDER' or mimeType = '$SHORTCUT')" else "",
                    ) +
                    "&fields=" +
                    encode(
                        "nextPageToken,files(id,name,mimeType,size,modifiedTime,shortcutDetails(targetId,targetMimeType))",
                    ) +
                    "&pageSize=1000&supportsAllDrives=true&includeItemsFromAllDrives=true" +
                    (page?.let { "&pageToken=" + encode(it) } ?: "")
            val json =
                try {
                    json("files?$query")
                } catch (e: SourceException) {
                    return Listing.Failed(e.error)
                }
            val items = json.optJSONArray("files") ?: return Listing.Failed(SourceError.Unknown)
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i)
                val id = item?.optString("id").orEmpty()
                val name = item?.optString("name").orEmpty()
                if (id.isEmpty() || name.isEmpty()) {
                    // An entry Drive described too poorly to use: the folder is incomplete, so
                    // nothing in it is marked missing.
                    complete = false
                    continue
                }
                val path = if (dir.path.isEmpty()) name else "${dir.path}/$name"
                val mime = item.optString("mimeType")
                if (mime == FOLDER) {
                    dirs += SourceDir(id, path)
                    continue
                }
                val target = item.optJSONObject("shortcutDetails")
                if (foldersOnly && mime == SHORTCUT && target?.optString("targetMimeType") == FOLDER) {
                    target.optString("targetId").ifEmpty { null }?.let { dirs += SourceDir(it, path) }
                    continue
                }
                // Google Docs and shortcuts have no bytes of their own: not media.
                if (!item.has("size")) continue
                val size = item.optString("size").toLongOrNull()
                val modified = runCatching { Instant.parse(item.optString("modifiedTime")) }.getOrNull()
                if (size == null || modified == null) {
                    complete = false
                    continue
                }
                files += SourceEntry(id, id, name, dir.path, size, modified, mime.ifEmpty { null })
            }
            page = json.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return Listing.Listed(files, dirs, complete)
    }

    override fun open(locator: String, pattern: ReadPattern): SourceFile =
        DriveFile(
            locator,
            json("files/$locator?fields=size&supportsAllDrives=true").optString("size").toLongOrNull()
                ?: throw SourceException(SourceError.ReadFailed, "Not a file with bytes of its own"),
            pattern,
        )

    override fun probe(locator: String): Presence =
        try {
            if (json(
                    "files/$locator?fields=trashed&supportsAllDrives=true",
                ).optBoolean("trashed")
            ) {
                Presence.Gone
            } else {
                Presence.Present
            }
        } catch (e: SourceException) {
            if (e.error == SourceError.NotFound) Presence.Gone else Presence.Unknown(e.error)
        }

    /**
     * Ranges read one request each. Sequential reads keep one response open from where
     * reading started, and reopen only when a read jumps.
     */
    private inner class DriveFile(private val id: String, override val size: Long, private val pattern: ReadPattern) :
        SourceFile {
        private val media = "$api/files/$id?alt=media&supportsAllDrives=true"
        private var stream: InputStream? = null
        private var streamAt = -1L
        private var received = 0L

        /** Bytes the network delivered, which is what the daily budget counts. */
        override val bytesReceived: Long get() = received

        @Synchronized
        override fun read(position: Long, dst: ByteBuffer): Int {
            if (position >= size) return -1
            val want = minOf(dst.remaining().toLong(), size - position).toInt()
            if (pattern == ReadPattern.Ranges) {
                return get(media, position until position + want).use { body -> fill(body, dst, want) }
            }
            if (position != streamAt) {
                stream?.close()
                stream = get(media, position until size)
                streamAt = position
            }
            return fill(stream!!, dst, want).also { streamAt += it }
        }

        private fun fill(body: InputStream, dst: ByteBuffer, want: Int): Int {
            val bytes = ByteArray(want)
            var read = 0
            try {
                while (read < want) {
                    val n = body.read(bytes, read, want - read)
                    if (n < 0) break
                    read += n
                }
            } catch (e: IOException) {
                throw SourceException(SourceError.Offline, e.message ?: "The connection dropped", e)
            }
            received += read
            if (read == 0) throw SourceException(SourceError.Changed, "The file ended early")
            dst.put(bytes, 0, read)
            return read
        }

        @Synchronized
        override fun close() {
            stream?.close()
            stream = null
        }
    }

    /** The JSON answer to a GET of [path], below the API root. */
    private fun json(path: String): JSONObject {
        val body =
            try {
                get("$api/$path").use(InputStream::readBytes)
            } catch (e: IOException) {
                throw SourceException(SourceError.Offline, e.message ?: "The connection dropped", e)
            }
        return try {
            JSONObject(String(body))
        } catch (e: JSONException) {
            throw SourceException(SourceError.Unknown, "Drive's answer could not be read", e)
        }
    }

    /**
     * A GET of [url], optionally of [range], with the user's token; retried once with a
     * fresh token when Drive refuses the one it had. The body is the caller's to close.
     */
    private fun get(url: String, range: LongRange? = null): InputStream {
        repeat(2) { attempt ->
            val token = tokens.token() ?: throw SourceException(SourceError.AuthExpired, "Sign in to Drive again")
            val connection =
                try {
                    (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = TIMEOUT_MILLIS
                        readTimeout = TIMEOUT_MILLIS
                        setRequestProperty("Authorization", "Bearer $token")
                        range?.let { setRequestProperty("Range", "bytes=${it.first}-${it.last}") }
                    }
                } catch (e: IOException) {
                    throw SourceException(SourceError.Offline, e.message ?: "No connection", e)
                }
            val status =
                try {
                    connection.responseCode
                } catch (e: IOException) {
                    throw SourceException(SourceError.Offline, e.message ?: "No connection", e)
                }
            if (status in 200..299) {
                return try {
                    connection.inputStream.also {
                        // A server may ignore the range and send the whole file from its start.
                        if (status == 200 && range != null && range.first > 0) it.skipNBytes(range.first)
                    }
                } catch (e: IOException) {
                    throw SourceException(SourceError.Offline, e.message ?: "The connection dropped", e)
                }
            }
            val reason = runCatching { connection.errorStream?.use { String(it.readBytes()) } }.getOrNull().orEmpty()
            connection.disconnect()
            if (status == 401 && attempt == 0) {
                tokens.invalidate(token)
                return@repeat
            }
            throw SourceException(classify(status, reason), "Drive answered $status")
        }
        throw SourceException(SourceError.AuthExpired, "Drive refused a fresh token")
    }

    private fun classify(status: Int, body: String): SourceError =
        when (status) {
            401 -> {
                SourceError.AuthExpired
            }

            403 -> {
                when {
                    FILE_REASONS.any { it in body } -> SourceError.ReadFailed
                    RATE_REASONS.any { it in body } -> SourceError.RateLimited
                    else -> SourceError.PermissionRevoked
                }
            }

            404 -> {
                SourceError.NotFound
            }

            429 -> {
                SourceError.RateLimited
            }

            else -> {
                SourceError.Unknown
            }
        }

    private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

    private companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        const val SHORTCUT = "application/vnd.google-apps.shortcut"
        const val TIMEOUT_MILLIS = 30_000

        val RATE_REASONS = listOf("rateLimitExceeded", "userRateLimitExceeded", "dailyLimitExceeded", "quotaExceeded")

        val FILE_REASONS = listOf("downloadQuotaExceeded", "cannotDownloadAbusiveFile")
    }
}
