// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import okhttp3.Authenticator
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant

/** Drive's REST API root. */
const val DRIVE_API = "https://www.googleapis.com/drive/v3"

/** Access tokens for Drive, from the user's sign-in (Android) or a fake (tests). */
interface TokenProvider {
    /** A current access token, or why there is none. Blocks: call off the main thread. */
    fun token(): Token

    /** The next [token] fetches a new one. */
    fun invalidate(token: String)
}

/** What asking for a Drive token gave. */
sealed interface Token {
    data class Granted(val value: String) : Token

    /** Only the user can let Light View read Drive again: they sign in. */
    data object SignInNeeded : Token

    data class Unavailable(val error: SourceError) : Token
}

/**
 * One Drive folder, read through the Drive REST API (v3) with GET requests only: it can
 * list, read byte ranges and check that a file exists, and nothing else. Locators are
 * Drive file IDs, so a moved or renamed file keeps its locator.
 *
 * Requests go through OkHttp: one shared connection pool (HTTP/2 to Drive), a refused
 * token replaced once ([Authenticator]), and one [DrivePacer] for the process, which
 * slows every request down when Drive asks, as rclone does.
 *
 * Every failure that remains is classified here, once: no network is
 * [SourceError.Offline], 401 is [SourceError.AuthExpired], 403 for rate or quota reasons
 * and 429 are [SourceError.RateLimited], other 403s [SourceError.PermissionRevoked], 404
 * [SourceError.NotFound], 5xx [SourceError.Unavailable], and the rest [SourceError.Unknown].
 *
 * @param folderId the library folder.
 * @param api Drive's API root; tests point it at a fake server.
 * @param client shared by every Drive source, so they share connections.
 * @param pacer shared by every Drive source; tests give one that does not wait.
 */
class DriveSource(
    folderId: String,
    private val tokens: TokenProvider,
    private val api: String = DRIVE_API,
    client: OkHttpClient = SHARED,
    pacer: DrivePacer = DrivePacer.DRIVE,
) : MediaSource {
    private val http =
        client
            .newBuilder()
            .authenticator(TokenRefresh(tokens))
            .addInterceptor(pacer)
            .build()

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

    /**
     * A file moved elsewhere in Drive is gone from the library. Every parent is followed: files
     * from before Drive's single-parent rule can have several.
     */
    override fun probe(locator: String): Presence =
        try {
            var level = listOf(locator)
            val asked = mutableSetOf(locator)
            repeat(MAX_DEPTH) {
                val above = mutableListOf<String>()
                for (id in level) {
                    // A folder gone or trashed ends only the paths up through it.
                    val file = parentsOf(id) ?: continue
                    if (file.optBoolean("trashed")) continue
                    val parents = file.optJSONArray("parents") ?: continue
                    val ids = (0 until parents.length()).map { parents.optString(it) }
                    if (rootId in ids) return Presence.Present
                    ids.filterTo(above) { it.isNotEmpty() && asked.add(it) }
                }
                if (above.isEmpty()) return Presence.Gone
                level = above
            }
            Presence.Gone
        } catch (e: SourceException) {
            if (e.error == SourceError.NotFound) Presence.Gone else Presence.Unknown(e.error)
        }

    /** File [id]'s trashed flag and parents; null when Drive has no such file. */
    private fun parentsOf(id: String): JSONObject? =
        try {
            json("files/$id?fields=trashed,parents&supportsAllDrives=true")
        } catch (e: SourceException) {
            if (e.error == SourceError.NotFound) null else throw e
        }

    /**
     * The email of the account the token reads Drive as, or null when Drive can't say now
     * (offline, signed out): it only labels the account.
     */
    fun accountEmail(): String? =
        try {
            json("about?fields=user(emailAddress)").optJSONObject("user")?.optString("emailAddress")?.ifEmpty { null }
        } catch (_: SourceException) {
            null
        }

    /** "root" names My Drive by alias, which no parent list shows. */
    private val rootId by lazy {
        if (root.id == "root") json("files/root?fields=id").getString("id") else root.id
    }

    /** Sequential reads keep a bounded response open, so bytes Drive sends past what is read stay few. */
    private inner class DriveFile(private val id: String, override val size: Long, private val pattern: ReadPattern) :
        SourceFile {
        private val media = "$api/files/$id?alt=media&supportsAllDrives=true"
        private var stream: InputStream? = null
        private var streamAt = -1L
        private var streamEnd = -1L
        private var received = 0L

        /** Bytes the network delivered, which is what the daily budget counts. */
        override val bytesReceived: Long get() = received

        @Synchronized
        override fun read(position: Long, dst: ByteBuffer): Int {
            if (position >= size) return -1
            val want = minOf(dst.remaining().toLong(), size - position).toInt()
            if (pattern == ReadPattern.Ranges) {
                return get(media, position until position + want, timedOut = SourceError.ReadFailed).use { body ->
                    fill(body, dst, want)
                }
            }
            if (position != streamAt || position >= streamEnd) {
                stream?.close()
                stream = null
                streamAt = -1
                streamEnd = minOf(size, position + CHUNK)
                stream = get(media, position until streamEnd, timedOut = SourceError.ReadFailed)
                streamAt = position
            }
            return try {
                fill(stream!!, dst, minOf(want.toLong(), streamEnd - position).toInt()).also { streamAt += it }
            } catch (e: SourceException) {
                // Part of the answer may be read, so the response no longer starts at streamAt.
                stream?.close()
                stream = null
                streamAt = -1
                throw e
            }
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
            } catch (e: SocketTimeoutException) {
                // Nothing arrived for the read timeout: this file's read failed, as a stall.
                throw SourceException(SourceError.ReadFailed, STALLED, e)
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
        return driveJson(body)
    }

    /**
     * A GET of [url], optionally of [range], with the user's token. The body is the
     * caller's to close; reading it may still throw [IOException], which callers report
     * as [SourceError.Offline] (an interrupted wait for the pacer is one too). An answer
     * that does not come within the read timeout is [timedOut]: for a file's bytes,
     * that file's [SourceError.ReadFailed].
     */
    private fun get(url: String, range: LongRange? = null, timedOut: SourceError = SourceError.Offline): InputStream {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Authorization", "Bearer ${tokens.bearer()}")
                .apply { range?.let { header("Range", "bytes=${it.first}-${it.last}") } }
                .get()
                .build()
        val response =
            try {
                http.newCall(request).execute()
            } catch (e: SocketTimeoutException) {
                throw SourceException(timedOut, STALLED, e)
            } catch (e: IOException) {
                throw SourceException(SourceError.Offline, e.message ?: "No connection", e)
            }
        if (!response.isSuccessful) throw driveFailure(response)
        return try {
            response.body.byteStream().also {
                // A server may ignore the range and send the whole file from its start.
                if (response.code == 200 && range != null && range.first > 0) it.skipExactly(range.first)
            }
        } catch (e: IOException) {
            response.close()
            throw SourceException(SourceError.Offline, e.message ?: "The connection dropped", e)
        }
    }

    /** Once only: a fresh token refused too means signing in again. */
    internal class TokenRefresh(private val tokens: TokenProvider) : Authenticator {
        override fun authenticate(route: okhttp3.Route?, response: Response): Request? {
            if (response.priorResponse != null) return null
            response.request
                .header("Authorization")
                ?.removePrefix("Bearer ")
                ?.let(tokens::invalidate)
            val fresh = (tokens.token() as? Token.Granted)?.value ?: return null
            return response.request
                .newBuilder()
                .header("Authorization", "Bearer $fresh")
                .build()
        }
    }

    private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

    internal companion object {
        val STALL_LIMIT: Duration = Duration.ofSeconds(60)

        const val MAX_DEPTH = 32

        /** Bytes one sequential request asks for; see [DriveFile]. */
        const val CHUNK = 8L shl 20
        val STALLED = "Received nothing for ${STALL_LIMIT.toSeconds()} s"

        /** One client for every Drive source: a shared pool and dispatcher. */
        val SHARED: OkHttpClient =
            OkHttpClient
                .Builder()
                .connectTimeout(Duration.ofSeconds(30))
                // The stall limit: a read that receives nothing for this long fails as its
                // file's, so one stuck file cannot hold up a pass, nor the viewer.
                .readTimeout(STALL_LIMIT)
                .build()

        const val FOLDER = "application/vnd.google-apps.folder"
        const val SHORTCUT = "application/vnd.google-apps.shortcut"

        val RATE_REASONS = listOf("rateLimitExceeded", "userRateLimitExceeded", "dailyLimitExceeded", "quotaExceeded")

        val FILE_REASONS = listOf("downloadQuotaExceeded", "cannotDownloadAbusiveFile")

        /** Drive's error answer [status] with [body], as a [SourceError]: the one classification every Drive client shares. */
        internal fun classify(status: Int, body: String): SourceError =
            when (status) {
                401 -> {
                    SourceError.AuthExpired
                }

                403 -> {
                    when {
                        // A full Drive refuses only writes, which only app data makes (sync's DriveFull).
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

                in 500..599 -> {
                    SourceError.Unavailable
                }

                else -> {
                    SourceError.Unknown
                }
            }
    }
}

/** [InputStream.skipNBytes] needs Android 14. */
private fun InputStream.skipExactly(count: Long) {
    var left = count
    while (left > 0) {
        val skipped = skip(left)
        if (skipped > 0) {
            left -= skipped
        } else {
            if (read() < 0) throw java.io.EOFException("The answer ended early")
            left--
        }
    }
}
