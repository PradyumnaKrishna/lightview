// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.space

import `in`.onpy.lightview.engine.backup.sync.format.read
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.common.objects
import `in`.onpy.lightview.engine.common.optText
import `in`.onpy.lightview.engine.common.readBytesUpTo
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.drive.DRIVE_API
import `in`.onpy.lightview.engine.source.drive.DrivePacer
import `in`.onpy.lightview.engine.source.drive.DriveSource
import `in`.onpy.lightview.engine.source.drive.REASON_BYTES
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import `in`.onpy.lightview.engine.source.drive.bearer
import `in`.onpy.lightview.engine.source.drive.driveFailure
import `in`.onpy.lightview.engine.source.drive.driveJson
import `in`.onpy.lightview.engine.source.drive.offlineOnDrop
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URLEncoder

data class AppDataFile(
    val id: String,
    val name: String,
    val size: Long,
    val properties: Map<String, String> = emptyMap(),
    val md5: String? = null,
)

/** Classified here, not as a [SourceError], since nothing else Light View does with Drive writes. */
class DriveFull : Exception("The user's Drive storage is full")

/** [more] when [next] is the next page's; otherwise it starts the changes after these. */
data class AppDataChanges(
    val changed: List<AppDataFile>,
    val removed: List<String>,
    val next: String,
    val more: Boolean,
)

/**
 * The only place Light View ever writes: its token has only the `drive.appdata` scope, and every
 * request names the app-data space. A full Drive is [DriveFull], which only app data can meet.
 */
interface AppData {
    fun list(prefix: String = ""): List<AppDataFile>

    fun isEmpty(except: String): Boolean

    fun startToken(): String

    /**
     * A reader that keeps each page's [AppDataChanges.next] once it has taken the page loses at
     * most the page in hand.
     */
    fun changes(token: String): AppDataChanges

    fun file(id: String): AppDataFile?

    /**
     * Nothing past [most] is read, so a planted file can't fill memory. Null when gone or too
     * large: a caller that must tell the two apart checks the listed size.
     */
    fun read(id: String, most: Long): ByteArray?

    /**
     * Neither the whole file nor the whole range is held at once. Null when gone; a file shorter
     * than the range ends early.
     */
    fun open(id: String, range: LongRange): InputStream?

    /**
     * Names need not be unique in Drive. A large file goes up in chunks, each tried again on its
     * own, so a failure costs a chunk, not the file; [sent] hears bytes as Drive accepts them.
     */
    fun create(
        name: String,
        bytes: ByteArray,
        properties: Map<String, String> = emptyMap(),
        sent: (bytes: Long) -> Unit = {},
    ): String

    fun create(
        name: String,
        content: File,
        properties: Map<String, String> = emptyMap(),
        sent: (bytes: Long) -> Unit = {},
    ): String

    /** Drive merges them: keys not given keep their values. */
    fun setProperties(id: String, properties: Map<String, String>)

    /** In one request, so a signature never stands beside other bytes. */
    fun update(id: String, bytes: ByteArray, properties: Map<String, String> = emptyMap())

    /** One gone already counts as deleted. */
    fun delete(id: String)

    /** Null when the account has no limit. */
    fun freeSpace(): Long?

    companion object {
        /** The chunk of a resumable upload: Drive asks for multiples of 256 KiB. */
        const val CHUNK = 8 shl 20

        const val CHANGES_PAGE = 100
    }
}

/** [tokens] have the `drive.appdata` scope only, never the media token. */
class DriveAppData(
    private val tokens: TokenProvider,
    private val api: String = DRIVE_API,
    log: Logger = Logger.None,
    client: OkHttpClient = DriveSource.SHARED,
    pacer: DrivePacer = DrivePacer.DRIVE,
) : AppData {
    private val http =
        client
            .newBuilder()
            .authenticator(DriveSource.TokenRefresh(tokens))
            .addInterceptor(RequestLog(log))
            .addInterceptor(pacer)
            .build()

    /**
     * No names or IDs, so the user's data never reaches the log. It runs outside the pacer, so its
     * waits are included.
     */
    private class RequestLog(private val log: Logger) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val segments = request.url.pathSegments
            val at = segments.indexOf("files")
            val endpoint =
                when {
                    at < 0 -> {
                        segments.lastOrNull().orEmpty()
                    }

                    at == segments.lastIndex -> {
                        if (request.url.queryParameter("q") !=
                            null
                        ) {
                            "files (listing)"
                        } else {
                            "files"
                        }
                    }

                    else -> {
                        "files/{id}" + segments.drop(at + 2).joinToString("") { "/$it" }
                    }
                }
            val started = System.nanoTime()
            val took = { (System.nanoTime() - started) / 1_000_000 }
            val response =
                try {
                    chain.proceed(request)
                } catch (e: IOException) {
                    log.debug("drive ${request.method} $endpoint failed ${e.javaClass.simpleName} ${took()} ms")
                    throw e
                }
            log.debug("drive ${request.method} $endpoint ${response.code} ${took()} ms")
            return response
        }
    }

    private val upload = api.replace("/drive/v3", "/upload/drive/v3")

    override fun list(prefix: String): List<AppDataFile> {
        val files = mutableListOf<AppDataFile>()
        // Drive's `contains` matches names by prefix; checked again here, as it is loose.
        val named = if (prefix.isEmpty()) "" else "&q=${encode("name contains '${prefix.replace("'", "\\'")}'")}"
        var page: String? = null
        do {
            val query =
                "files?spaces=$SPACE&pageSize=1000$named&fields=nextPageToken,files($FIELDS)" +
                    (page?.let { "&pageToken=${encode(it)}" } ?: "")
            val answer = answer("$api/$query")
            answer.optJSONArray("files")?.objects()?.mapTo(files, ::fileOf)
            page = answer.optText("nextPageToken")
        } while (page != null)
        return files.filter { it.name.startsWith(prefix) }
    }

    override fun isEmpty(except: String): Boolean {
        // Drive's `contains` matches names by prefix.
        val others = encode("not name contains '${except.replace("'", "\\'")}'")
        val answer = answer("$api/files?spaces=$SPACE&pageSize=1&q=$others&fields=files(id)")
        return (answer.optJSONArray("files")?.length() ?: 0) == 0
    }

    override fun startToken(): String = answer("$api/changes/startPageToken?spaces=$SPACE").getString("startPageToken")

    override fun changes(token: String): AppDataChanges {
        val answer =
            answer(
                "$api/changes?spaces=$SPACE&pageSize=${AppData.CHANGES_PAGE}&pageToken=${encode(token)}" +
                    "&fields=nextPageToken,newStartPageToken,changes(fileId,removed,file($FIELDS,trashed))",
            )
        val changed = mutableListOf<AppDataFile>()
        val removed = mutableListOf<String>()
        for (change in answer.optJSONArray("changes")?.objects().orEmpty()) {
            val file = change.optJSONObject("file")
            if (change.optBoolean("removed") || file == null || file.optBoolean("trashed")) {
                removed += change.getString("fileId")
            } else {
                changed += fileOf(file)
            }
        }
        val start = answer.optText("newStartPageToken")
        return AppDataChanges(changed, removed, start ?: answer.getString("nextPageToken"), more = start == null)
    }

    override fun file(id: String): AppDataFile? =
        unlessGone { fileOf(answer("$api/files/${encode(id)}?fields=$FIELDS")) }

    override fun read(id: String, most: Long): ByteArray? =
        unlessGone {
            call(Request.Builder().url("$api/files/${encode(id)}?alt=media")) { response ->
                if (response.body.contentLength() > most) {
                    null
                } else {
                    response.body
                        .byteStream()
                        .readBytesUpTo((most + 1).toInt())
                        .takeIf { it.size <= most }
                }
            }
        }

    override fun open(id: String, range: LongRange): InputStream? {
        val response =
            unlessGone {
                send(
                    Request
                        .Builder()
                        .url("$api/files/${encode(id)}?alt=media")
                        .header("Range", "bytes=${range.first}-${range.last}"),
                )
            } ?: return null
        val stream = RangeStream(response, range.last - range.first + 1)
        // A server that ignores Range sends the whole file: the part asked for is cut from it.
        if (response.code != PARTIAL) stream.skipped(range.first)
        return stream
    }

    override fun create(
        name: String,
        bytes: ByteArray,
        properties: Map<String, String>,
        sent: (bytes: Long) -> Unit,
    ): String {
        val metadata = metadataOf(name, properties)
        if (bytes.size > AppData.CHUNK) {
            return createResumable(metadata, bytes.size.toLong(), sent) { from, length ->
                bytes.copyOfRange(from.toInt(), from.toInt() + length)
            }
        }
        val body =
            MultipartBody
                .Builder()
                .setType("multipart/related".toMediaType())
                .addPart(metadata.toRequestBody(JSON))
                .addPart(bytes.toRequestBody(OCTETS))
                .build()
        return answer("$upload/files?uploadType=multipart&fields=id") { it.post(body) }
            .getString("id")
            .also { sent(bytes.size.toLong()) }
    }

    override fun create(
        name: String,
        content: File,
        properties: Map<String, String>,
        sent: (bytes: Long) -> Unit,
    ): String {
        if (content.length() <= AppData.CHUNK) return create(name, content.readBytes(), properties, sent)
        return RandomAccessFile(content, "r").use { file ->
            createResumable(metadataOf(name, properties), file.length(), sent) { from, length ->
                ByteArray(length).also {
                    file.seek(from)
                    file.readFully(it)
                }
            }
        }
    }

    private fun metadataOf(name: String, properties: Map<String, String>): String =
        JSONObject()
            .put("name", name)
            .put("parents", JSONArray().put(SPACE))
            .apply { if (properties.isNotEmpty()) put("appProperties", JSONObject(properties)) }
            .toString()

    /**
     * A chunk whose connection drops is asked about and sent again from where Drive is, up to
     * [CHUNK_TRIES] times in a row.
     */
    private fun createResumable(
        metadata: String,
        total: Long,
        sent: (bytes: Long) -> Unit,
        part: (from: Long, length: Int) -> ByteArray,
    ): String {
        val session =
            call(
                Request
                    .Builder()
                    .url("$upload/files?uploadType=resumable&fields=id")
                    .header("X-Upload-Content-Type", OCTETS.toString())
                    .header("X-Upload-Content-Length", "$total")
                    .post(metadata.toRequestBody(JSON)),
            ) { it.header("Location") } ?: throw SourceException(SourceError.Unknown, "Drive gave no upload session")
        var held = 0L
        var tries = 0
        while (true) {
            val end = minOf(held + AppData.CHUNK, total)
            val step =
                try {
                    chunk(session, part(held, (end - held).toInt()), "bytes $held-${end - 1}/$total")
                } catch (e: SourceException) {
                    if (e.error != SourceError.Offline || ++tries > CHUNK_TRIES) throw e
                    chunk(session, ByteArray(0), "bytes */$total")
                }
            when (step) {
                is Chunked.Done -> {
                    sent(total - held)
                    return step.id
                }

                is Chunked.Received -> {
                    if (step.upTo > held) {
                        sent(step.upTo - held)
                        held = step.upTo
                        tries = 0
                    }
                }
            }
        }
    }

    private sealed interface Chunked {
        class Done(val id: String) : Chunked

        class Received(val upTo: Long) : Chunked
    }

    private fun chunk(session: String, part: ByteArray, range: String): Chunked =
        call(
            Request
                .Builder()
                .url(session)
                .header("Content-Range", range)
                .put(part.toRequestBody(OCTETS)),
        ) { r ->
            if (r.code == RESUME_INCOMPLETE) {
                // "bytes=0-N": Drive holds N + 1 bytes; none when it gives no range.
                Chunked.Received(
                    r
                        .header("Range")
                        ?.substringAfterLast('-')
                        ?.toLongOrNull()
                        ?.plus(1) ?: 0,
                )
            } else {
                Chunked.Done(driveJson(r.body.bytes()).getString("id"))
            }
        }

    /** A 308 (more of a resumable upload wanted) counts as taken; a full Drive throws [DriveFull]. */
    private fun send(builder: Request.Builder): Response {
        val request = builder.header("Authorization", "Bearer ${tokens.bearer()}").build()
        val response = offlineOnDrop { http.newCall(request).execute() }
        if (response.isSuccessful || response.code == RESUME_INCOMPLETE) return response
        val full =
            response.code == 403 &&
                try {
                    STORAGE_FULL in response.peekBody(REASON_BYTES).string()
                } catch (_: IOException) {
                    false
                }
        if (full) {
            response.close()
            throw DriveFull()
        }
        throw driveFailure(response)
    }

    private fun <T> call(builder: Request.Builder, read: (Response) -> T): T =
        send(builder).use { offlineOnDrop { read(it) } }

    private fun answer(url: String, method: (Request.Builder) -> Request.Builder = { it.get() }): JSONObject =
        call(method(Request.Builder().url(url))) { driveJson(it.body.bytes()) }

    private inline fun <T> unlessGone(block: () -> T): T? =
        try {
            block()
        } catch (e: SourceException) {
            if (e.error != SourceError.NotFound) throw e
            null
        }

    override fun setProperties(id: String, properties: Map<String, String>) {
        val body = JSONObject().put("appProperties", JSONObject(properties)).toString().toRequestBody(JSON)
        call(Request.Builder().url("$api/files/${encode(id)}?fields=id").patch(body)) {}
    }

    override fun update(id: String, bytes: ByteArray, properties: Map<String, String>) {
        if (properties.isEmpty()) {
            val media = bytes.toRequestBody(OCTETS)
            call(Request.Builder().url("$upload/files/${encode(id)}?uploadType=media").patch(media)) {}
            return
        }
        val body =
            MultipartBody
                .Builder()
                .setType("multipart/related".toMediaType())
                .addPart(JSONObject().put("appProperties", JSONObject(properties)).toString().toRequestBody(JSON))
                .addPart(bytes.toRequestBody(OCTETS))
                .build()
        call(Request.Builder().url("$upload/files/${encode(id)}?uploadType=multipart&fields=id").patch(body)) {}
    }

    override fun delete(id: String) {
        unlessGone { call(Request.Builder().url("$api/files/${encode(id)}").delete()) {} }
    }

    override fun freeSpace(): Long? {
        val quota = answer("$api/about?fields=storageQuota").optJSONObject("storageQuota")
        // Drive gives no limit for an account without one; sizes come as decimal strings.
        val limit = quota?.optString("limit")?.toLongOrNull() ?: return null
        return (limit - (quota.optString("usage").toLongOrNull() ?: 0)).coerceAtLeast(0)
    }

    private fun fileOf(o: JSONObject) =
        AppDataFile(
            o.getString("id"),
            o.optString("name"),
            o.optString("size").toLongOrNull() ?: 0,
            o
                .optJSONObject("appProperties")
                ?.let { p ->
                    p.keys().asSequence().associateWith { p.getString(it) }
                }.orEmpty(),
            o.optText("md5Checksum"),
        )

    private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

    private companion object {
        const val SPACE = "appDataFolder"

        const val FIELDS = "id,name,size,appProperties,md5Checksum"

        const val STORAGE_FULL = "storageQuotaExceeded"

        const val RESUME_INCOMPLETE = 308

        const val CHUNK_TRIES = 3

        const val PARTIAL = 206
        val JSON = "application/json; charset=UTF-8".toMediaType()
        val OCTETS = "application/octet-stream".toMediaType()
    }
}

/** For reads not counted against the daily limit (choices, entries, epochs) but shown in today's use. */
class RecordedAppData(private val data: AppData, private val record: (bytes: Long) -> Unit) : AppData by data {
    override fun read(id: String, most: Long): ByteArray? = data.read(id, most)?.also { record(it.size.toLong()) }
}

private class RangeStream(private val response: Response, private var left: Long) : InputStream() {
    private val body = response.body.byteStream()

    fun skipped(bytes: Long) {
        var skip = bytes
        val buffer = ByteArray(SKIP_BUFFER)
        while (skip > 0) {
            val n = io { body.read(buffer, 0, minOf(skip, buffer.size.toLong()).toInt()) }
            if (n < 0) {
                left = 0
                return
            }
            skip -= n
        }
    }

    override fun read(): Int {
        if (left <= 0) return -1
        return io { body.read() }.also { if (it >= 0) left-- }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (left <= 0) return -1
        return io { body.read(b, off, minOf(len.toLong(), left).toInt()) }.also { if (it > 0) left -= it }
    }

    override fun close() = response.close()

    private inline fun <T> io(read: () -> T): T = offlineOnDrop("Connection lost", read)

    private companion object {
        const val SKIP_BUFFER = 64 shl 10
    }
}
