// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.common.optText
import `in`.onpy.lightview.engine.common.parsedOrNull
import `in`.onpy.lightview.engine.source.Change
import `in`.onpy.lightview.engine.source.ChangeFeed
import `in`.onpy.lightview.engine.source.Changes
import `in`.onpy.lightview.engine.source.FeedCursor
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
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

const val DRIVE_API = "https://www.googleapis.com/drive/v3"

interface TokenProvider {
    /** Blocks: call off the main thread. */
    fun token(): Token

    /** The next [token] fetches a new one. */
    fun invalidate(token: String)
}

sealed interface Token {
    data class Granted(val value: String) : Token

    data object SignInNeeded : Token

    data class Unavailable(val error: SourceError) : Token
}

/** Locators are Drive file IDs, so a moved or renamed file keeps its locator. */
class DriveSource(
    folderId: String,
    private val tokens: TokenProvider,
    private val api: String = DRIVE_API,
    client: OkHttpClient = SHARED,
    pacer: DrivePacer = DrivePacer.DRIVE,
) : MediaSource,
    ChangeFeed {
    private val drive = DriveHttp(tokens, pacer, client)

    override val root = SourceDir(folderId, "")

    override fun list(dir: SourceDir): Listing = listing(dir, foldersOnly = false)

    /** Shortcuts to folders count, as their targets, as rclone follows them. */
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
                    target.optText("targetId")?.let { dirs += SourceDir(it, path) }
                    continue
                }
                // Google Docs and shortcuts have no bytes of their own: not media.
                if (!item.has("size")) continue
                val size = item.optString("size").toLongOrNull()
                val modified = parsedOrNull { Instant.parse(item.optString("modifiedTime")) }
                if (size == null || modified == null) {
                    complete = false
                    continue
                }
                files += SourceEntry(id, name, dir.path, size, modified, mime.ifEmpty { null })
            }
            page = json.optText("nextPageToken")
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

    override fun cursor(): FeedCursor =
        try {
            val folder = json("files/${root.id}?fields=driveId,ownedByMe&supportsAllDrives=true")
            val sharedDrive = folder.optText("driveId")
            // Nobody owns what is in a shared drive.
            val shared = sharedDrive == null && !folder.optBoolean("ownedByMe", true)
            json("changes/startPageToken?supportsAllDrives=true" + ChangeLog(sharedDrive).query)
                .optText("startPageToken")
                ?.let { FeedCursor.At(ChangeLog(sharedDrive).cursor(it), shared) }
                ?: FeedCursor.Failed(SourceError.Unknown)
        } catch (e: SourceException) {
            FeedCursor.Failed(e.error)
        }

    override fun changesSince(cursor: String): Changes {
        val log = ChangeLog.of(cursor)
        val changes = mutableListOf<Change>()
        var page = cursor.substringAfter('/')
        while (true) {
            val json =
                try {
                    json(
                        "changes?pageToken=${encode(page)}&fields=" +
                            encode(
                                "nextPageToken,newStartPageToken,changes(changeType,fileId,removed," +
                                    "file(id,name,mimeType,size,modifiedTime,parents,trashed))",
                            ) +
                            "&pageSize=1000&includeRemoved=true&spaces=drive&supportsAllDrives=true" +
                            log.query,
                        cursorAnswer = true,
                    )
                } catch (_: CursorExpired) {
                    return Changes.Expired
                } catch (e: SourceException) {
                    return Changes.Failed(e.error)
                }
            val items = json.optJSONArray("changes") ?: return Changes.Failed(SourceError.Unknown)
            try {
                for (i in 0 until items.length()) items.optJSONObject(i)?.let(::change)?.let(changes::add)
            } catch (e: SourceException) {
                return Changes.Failed(e.error)
            }
            json.optText("newStartPageToken")?.let { return Changes.Read(changes, log.cursor(it)) }
            page = json.optText("nextPageToken") ?: return Changes.Failed(SourceError.Unknown)
        }
    }

    private fun change(item: JSONObject): Change? {
        if (item.optString("changeType") == "drive") return null
        val id = item.optText("fileId") ?: return null
        val file = item.optJSONObject("file")
        if (item.optBoolean("removed") || file == null || file.optBoolean("trashed")) return Change.Removed(id)
        val name = file.optText("name") ?: return null
        val parents =
            file.optJSONArray("parents")?.let { list ->
                (0 until list.length()).map { list.optString(it) }.filter { it.isNotEmpty() }.map {
                    // My Drive by its alias: no parent list names it so.
                    if (root.id == "root" && it == rootId) "root" else it
                }
            } ?: return null
        val mime = file.optString("mimeType")
        if (mime == FOLDER) return Change.Folder(SourceDir(id, name), parents)
        if (!file.has("size")) return null
        val size = file.optString("size").toLongOrNull() ?: return null
        val modified = parsedOrNull { Instant.parse(file.optString("modifiedTime")) } ?: return null
        return Change.File(id, name, size, modified, mime.ifEmpty { null }, parents)
    }

    private fun parentsOf(id: String): JSONObject? =
        try {
            json("files/$id?fields=trashed,parents&supportsAllDrives=true")
        } catch (e: SourceException) {
            if (e.error == SourceError.NotFound) null else throw e
        }

    /** Null when Drive can't say now. The account's tokens, folders and sync are kept by it. */
    fun accountEmail(): String? =
        try {
            json("about?fields=user(emailAddress)").optJSONObject("user")?.optText("emailAddress")
        } catch (_: SourceException) {
            null
        }

    /** "root" names My Drive by alias, which no parent list shows. Asks Drive, and throws [SourceException]. */
    val rootId by lazy {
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
            // A whole photo is read in one call: a copy would hold it twice.
            val direct = dst.hasArray()
            val bytes = if (direct) dst.array() else ByteArray(want)
            val start = if (direct) dst.arrayOffset() + dst.position() else 0
            var read = 0
            offlineOnDrop(DROPPED) {
                try {
                    while (read < want) {
                        val n = body.read(bytes, start + read, want - read)
                        if (n < 0) break
                        read += n
                    }
                } catch (e: SocketTimeoutException) {
                    // Nothing arrived for the read timeout: this file's read failed, as a stall.
                    throw SourceException(SourceError.ReadFailed, STALLED, e)
                }
            }
            received += read
            if (read == 0) throw SourceException(SourceError.Changed, "The file ended early")
            if (direct) dst.position(dst.position() + read) else dst.put(bytes, 0, read)
            return read
        }

        @Synchronized
        override fun close() {
            stream?.close()
            stream = null
        }
    }

    private fun json(path: String, cursorAnswer: Boolean = false): JSONObject {
        val body = offlineOnDrop(DROPPED) { get("$api/$path", cursorAnswer = cursorAnswer).use(InputStream::readBytes) }
        return drive.json(body)
    }

    /** The body is the caller's to close; reading it may still throw [IOException]. */
    private fun get(
        url: String,
        range: LongRange? = null,
        timedOut: SourceError = SourceError.Offline,
        cursorAnswer: Boolean = false,
    ): InputStream {
        val request =
            Request
                .Builder()
                .url(url)
                .apply { range?.let { header("Range", "bytes=${it.first}-${it.last}") } }
                .get()
        val response = drive.send(request, stalled = timedOut)
        if (!response.isSuccessful) {
            if (cursorAnswer && refusesCursor(response)) {
                response.close()
                throw CursorExpired()
            }
            throw drive.failure(response)
        }
        return try {
            response.body.byteStream().also {
                // A server may ignore the range and send the whole file from its start.
                if (response.code == 200 && range != null && range.first > 0) it.skipExactly(range.first)
            }
        } catch (e: IOException) {
            response.close()
            throw SourceException(SourceError.Offline, e.message ?: DROPPED, e)
        }
    }

    /** Drive answers 400 naming the token; 410, as Google's other change feeds answer, is taken too. */
    private fun refusesCursor(response: Response): Boolean =
        response.code == 410 || (response.code == 400 && "pageToken" in drive.reason(response))

    private class CursorExpired : RuntimeException("Drive no longer takes this change cursor")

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

        const val CHUNK = 8L shl 20
        val STALLED = "Received nothing for ${STALL_LIMIT.toSeconds()} s"
        const val DROPPED = "The connection dropped"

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

        internal fun classify(status: Int, body: String): SourceError =
            when (status) {
                401 -> {
                    SourceError.AuthExpired
                }

                403 -> {
                    when {
                        // storageQuotaExceeded (a full Drive) refuses only writes, which only app
                        // data makes; sync handles it as DriveFull.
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

/**
 * Drive keeps each shared drive's changes apart from the user's own, for which [sharedDrive] is null, so
 * a cursor says whose it is.
 */
private class ChangeLog(private val sharedDrive: String?) {
    val query = if (sharedDrive == null) "" else "&driveId=$sharedDrive&includeItemsFromAllDrives=true"

    fun cursor(token: String) = if (sharedDrive == null) token else "$sharedDrive/$token"

    companion object {
        fun of(cursor: String) = ChangeLog(cursor.substringBefore('/', "").ifEmpty { null })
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
