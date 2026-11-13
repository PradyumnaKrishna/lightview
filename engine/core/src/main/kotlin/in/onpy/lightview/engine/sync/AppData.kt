// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.source.DRIVE_API
import `in`.onpy.lightview.engine.source.DrivePacer
import `in`.onpy.lightview.engine.source.DriveSource
import `in`.onpy.lightview.engine.source.REASON_BYTES
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.TokenProvider
import `in`.onpy.lightview.engine.source.bearer
import `in`.onpy.lightview.engine.source.driveFailure
import `in`.onpy.lightview.engine.source.driveJson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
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

/** What changed in app data since a page token: files added or rewritten, files removed, and the token to ask from next. */
data class AppDataChanges(val changed: List<AppDataFile>, val removed: List<String>, val next: String)

/**
 * The only place Light View ever writes: its token has only the `drive.appdata` scope, and every
 * request names the app-data space. A full Drive is [DriveFull], which only app data can meet.
 */
interface AppData {
    fun list(prefix: String = ""): List<AppDataFile>

    /** Whether app data holds no file at all, asked with one small request. */
    fun isEmpty(): Boolean

    fun startToken(): String

    /** What changed since [token]. */
    fun changes(token: String): AppDataChanges

    fun file(id: String): AppDataFile?

    fun read(id: String): ByteArray

    /** Bytes [range] of file [id] (an HTTP range read): the whole file never comes down for a part of it. */
    fun read(id: String, range: LongRange): ByteArray

    /**
     * Creates a file named [name] with [properties]; returns its ID. Names need not be unique
     * in Drive. A large file goes up in chunks ([CHUNK]), each tried again on its own when a
     * connection drops, so a failure costs a chunk, not the file.
     */
    fun create(name: String, bytes: ByteArray, properties: Map<String, String> = emptyMap()): String

    /** Drive merges them: keys not given keep their values. */
    fun setProperties(id: String, properties: Map<String, String>)

    fun update(id: String, bytes: ByteArray)

    fun delete(id: String)

    /** Null when the account has no limit. */
    fun freeSpace(): Long?

    companion object {
        /** The chunk of a resumable upload: Drive asks for multiples of 256 KiB. */
        const val CHUNK = 8 shl 20
    }
}

/**
 * [AppData] over Drive's REST API (v3).
 *
 * @param tokens access tokens with the `drive.appdata` scope only, never the media token.
 */
class DriveAppData(
    private val tokens: TokenProvider,
    private val api: String = DRIVE_API,
    client: OkHttpClient = DriveSource.SHARED,
    pacer: DrivePacer = DrivePacer.DRIVE,
) : AppData {
    private val http =
        client
            .newBuilder()
            .authenticator(DriveSource.TokenRefresh(tokens))
            .addInterceptor(pacer)
            .build()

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
            val answer = json(request("$api/$query"))
            val all = answer.optJSONArray("files")
            for (i in 0 until (all?.length() ?: 0)) files += fileOf(all!!.getJSONObject(i))
            page = answer.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return files.filter { it.name.startsWith(prefix) }
    }

    override fun isEmpty(): Boolean =
        (json(request("$api/files?spaces=$SPACE&pageSize=1&fields=files(id)")).optJSONArray("files")?.length() ?: 0) ==
            0

    override fun startToken(): String =
        json(request("$api/changes/startPageToken?spaces=$SPACE")).getString("startPageToken")

    override fun changes(token: String): AppDataChanges {
        val changed = mutableListOf<AppDataFile>()
        val removed = mutableListOf<String>()
        var page = token
        while (true) {
            val answer =
                json(
                    request(
                        "$api/changes?spaces=$SPACE&pageSize=1000&pageToken=${encode(page)}" +
                            "&fields=nextPageToken,newStartPageToken,changes(fileId,removed,file($FIELDS,trashed))",
                    ),
                )
            val all = answer.optJSONArray("changes")
            for (i in 0 until (all?.length() ?: 0)) {
                val change = all!!.getJSONObject(i)
                val file = change.optJSONObject("file")
                if (change.optBoolean("removed") || file == null || file.optBoolean("trashed")) {
                    removed += change.getString("fileId")
                } else {
                    changed += fileOf(file)
                }
            }
            answer.optString("newStartPageToken").ifEmpty { null }?.let { return AppDataChanges(changed, removed, it) }
            page = answer.getString("nextPageToken")
        }
    }

    override fun file(id: String): AppDataFile? =
        try {
            fileOf(json(request("$api/files/${encode(id)}?fields=$FIELDS")))
        } catch (e: SourceException) {
            if (e.error == SourceError.NotFound) null else throw e
        }

    override fun read(id: String): ByteArray = request("$api/files/${encode(id)}?alt=media")

    override fun read(id: String, range: LongRange): ByteArray {
        val bytes =
            request(
                "$api/files/${encode(id)}?alt=media",
            ) { it.get().header("Range", "bytes=${range.first}-${range.last}") }
        val length = (range.last - range.first + 1).toInt()
        // A server that ignores Range sends the whole file: the part asked for is cut from it.
        return if (bytes.size > length) bytes.copyOfRange(range.first.toInt(), range.first.toInt() + length) else bytes
    }

    override fun create(name: String, bytes: ByteArray, properties: Map<String, String>): String {
        val metadata =
            JSONObject()
                .put("name", name)
                .put("parents", JSONArray().put(SPACE))
                .apply { if (properties.isNotEmpty()) put("appProperties", JSONObject(properties)) }
                .toString()
        if (bytes.size > AppData.CHUNK) return createResumable(metadata, bytes)
        val body =
            MultipartBody
                .Builder()
                .setType("multipart/related".toMediaType())
                .addPart(metadata.toRequestBody(JSON))
                .addPart(bytes.toRequestBody(OCTETS))
                .build()
        return json(request("$upload/files?uploadType=multipart&fields=id") { it.post(body) }).getString("id")
    }

    /**
     * Drive's resumable upload: a session, then [AppData.CHUNK]s. A chunk whose connection
     * drops is asked about (how much Drive has) and sent again from there, up to
     * [CHUNK_TRIES] times in a row; any other failure ends the upload, and the session with it.
     */
    private fun createResumable(metadata: String, bytes: ByteArray): String {
        val total = bytes.size
        val session =
            call(
                Request
                    .Builder()
                    .url("$upload/files?uploadType=resumable&fields=id")
                    .header("X-Upload-Content-Type", OCTETS.toString())
                    .header("X-Upload-Content-Length", "$total")
                    .post(metadata.toRequestBody(JSON)),
            ) { it.header("Location") } ?: throw SourceException(SourceError.Unknown, "Drive gave no upload session")
        var sent = 0
        var tries = 0
        while (true) {
            val end = minOf(sent + AppData.CHUNK, total)
            val step =
                try {
                    chunk(session, bytes.copyOfRange(sent, end), "bytes $sent-${end - 1}/$total")
                } catch (e: SourceException) {
                    if (e.error != SourceError.Offline || ++tries > CHUNK_TRIES) throw e
                    chunk(session, ByteArray(0), "bytes */$total")
                }
            when (step) {
                is Chunked.Done -> return step.id
                is Chunked.Received -> if (step.upTo > sent) tries = 0.also { sent = step.upTo }
            }
        }
    }

    private sealed interface Chunked {
        class Done(val id: String) : Chunked

        class Received(val upTo: Int) : Chunked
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
                        ?.toIntOrNull()
                        ?.plus(1) ?: 0,
                )
            } else {
                Chunked.Done(json(r.body.bytes()).getString("id"))
            }
        }

    /**
     * One request with the app-data token whose answer [read] takes, a 308 (more of a
     * resumable upload wanted) included; failures as for [request].
     */
    private fun <T> call(builder: Request.Builder, read: (okhttp3.Response) -> T): T {
        val request = builder.header("Authorization", "Bearer ${tokens.bearer()}").build()
        try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful && response.code != RESUME_INCOMPLETE) {
                    if (response.code == 403 && STORAGE_FULL in response.peekBody(REASON_BYTES).string()) {
                        throw DriveFull()
                    }
                    throw driveFailure(response)
                }
                return read(response)
            }
        } catch (e: IOException) {
            throw SourceException(SourceError.Offline, e.message ?: "No connection", e)
        }
    }

    override fun setProperties(id: String, properties: Map<String, String>) {
        val body = JSONObject().put("appProperties", JSONObject(properties)).toString().toRequestBody(JSON)
        request("$api/files/${encode(id)}?fields=id") { it.patch(body) }
    }

    override fun update(id: String, bytes: ByteArray) {
        request("$upload/files/${encode(id)}?uploadType=media") { it.patch(bytes.toRequestBody(OCTETS)) }
    }

    override fun delete(id: String) {
        request("$api/files/${encode(id)}") { it.delete() }
    }

    override fun freeSpace(): Long? {
        val quota = json(request("$api/about?fields=storageQuota")).optJSONObject("storageQuota")
        // Drive gives no limit for an account without one; sizes come as decimal strings.
        val limit = quota?.optString("limit")?.toLongOrNull() ?: return null
        return (limit - (quota.optString("usage").toLongOrNull() ?: 0)).coerceAtLeast(0)
    }

    /** One request with the app-data token; the answer's body, or a classified [SourceException]. */
    private fun request(url: String, method: (Request.Builder) -> Request.Builder = { it.get() }): ByteArray {
        val request = method(Request.Builder().url(url).header("Authorization", "Bearer ${tokens.bearer()}")).build()
        try {
            val response = http.newCall(request).execute()
            if (!response.isSuccessful) {
                if (response.code == 403 && STORAGE_FULL in response.peekBody(REASON_BYTES).string()) {
                    response.close()
                    throw DriveFull()
                }
                throw driveFailure(response)
            }
            return response.use { it.body.bytes() }
        } catch (e: IOException) {
            throw SourceException(SourceError.Offline, e.message ?: "No connection", e)
        }
    }

    private fun json(body: ByteArray): JSONObject = driveJson(body)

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
            o.optString("md5Checksum").ifEmpty { null },
        )

    private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

    private companion object {
        const val SPACE = "appDataFolder"

        /** What is asked of each file listed. */
        const val FIELDS = "id,name,size,appProperties,md5Checksum"

        const val STORAGE_FULL = "storageQuotaExceeded"

        const val RESUME_INCOMPLETE = 308

        const val CHUNK_TRIES = 3
        val JSON = "application/json; charset=UTF-8".toMediaType()
        val OCTETS = "application/octet-stream".toMediaType()
    }
}
