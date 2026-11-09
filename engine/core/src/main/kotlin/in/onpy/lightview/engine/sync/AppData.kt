// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.source.DRIVE_API
import `in`.onpy.lightview.engine.source.DrivePacer
import `in`.onpy.lightview.engine.source.DriveSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.Token
import `in`.onpy.lightview.engine.source.TokenProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/** A file in Light View's app data: Drive's [id], its [name] and [size]. */
data class AppDataFile(val id: String, val name: String, val size: Long)

/** What changed in app data since a page token: files added or rewritten, files removed, and the token to ask from next. */
data class AppDataChanges(val changed: List<AppDataFile>, val removed: List<String>, val next: String)

/**
 * Light View's own hidden folder in the user's Drive (Drive's `appDataFolder`): the only
 * place Light View ever writes. The user's files are out of its reach
 * by construction: the token it is given has only the `drive.appdata` scope, and every
 * request names the app-data space.
 *
 * Every failure is a [SourceException], classified as for the media source.
 */
interface AppData {
    /** Every file in app data. */
    fun list(): List<AppDataFile>

    fun startToken(): String

    /** What changed since [token]. */
    fun changes(token: String): AppDataChanges

    fun read(id: String): ByteArray

    /** Creates a file named [name]; returns its ID. Names need not be unique in Drive. */
    fun create(name: String, bytes: ByteArray): String

    fun update(id: String, bytes: ByteArray)

    fun delete(id: String)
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

    override fun list(): List<AppDataFile> {
        val files = mutableListOf<AppDataFile>()
        var page: String? = null
        do {
            val query =
                "files?spaces=$SPACE&pageSize=1000&fields=nextPageToken,files(id,name,size)" +
                    (page?.let { "&pageToken=${encode(it)}" } ?: "")
            val answer = json(request("$api/$query"))
            val all = answer.optJSONArray("files")
            for (i in 0 until (all?.length() ?: 0)) files += fileOf(all!!.getJSONObject(i))
            page = answer.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return files
    }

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
                            "&fields=nextPageToken,newStartPageToken,changes(fileId,removed,file(id,name,size,trashed))",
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

    override fun read(id: String): ByteArray = request("$api/files/${encode(id)}?alt=media")

    override fun create(name: String, bytes: ByteArray): String {
        val metadata = JSONObject().put("name", name).put("parents", JSONArray().put(SPACE)).toString()
        val body =
            MultipartBody
                .Builder()
                .setType("multipart/related".toMediaType())
                .addPart(metadata.toRequestBody(JSON))
                .addPart(bytes.toRequestBody(OCTETS))
                .build()
        return json(request("$upload/files?uploadType=multipart&fields=id") { it.post(body) }).getString("id")
    }

    override fun update(id: String, bytes: ByteArray) {
        request("$upload/files/${encode(id)}?uploadType=media") { it.patch(bytes.toRequestBody(OCTETS)) }
    }

    override fun delete(id: String) {
        request("$api/files/${encode(id)}") { it.delete() }
    }

    /** One request with the app-data token; the answer's body, or a classified [SourceException]. */
    private fun request(url: String, method: (Request.Builder) -> Request.Builder = { it.get() }): ByteArray {
        val token =
            when (val t = tokens.token()) {
                is Token.Granted -> t.value
                Token.SignInNeeded -> throw SourceException(SourceError.AuthExpired, "Sign in to Drive again")
                is Token.Unavailable -> throw SourceException(t.error, "No Drive token now")
            }
        val request = method(Request.Builder().url(url).header("Authorization", "Bearer $token")).build()
        try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val reason = runCatching { response.peekBody(REASON_BYTES).string() }.getOrDefault("")
                    throw SourceException(
                        DriveSource.classify(response.code, reason),
                        "Drive answered ${response.code}",
                    )
                }
                return response.body.bytes()
            }
        } catch (e: IOException) {
            throw SourceException(SourceError.Offline, e.message ?: "No connection", e)
        }
    }

    private fun json(body: ByteArray): JSONObject =
        try {
            JSONObject(String(body))
        } catch (e: JSONException) {
            throw SourceException(SourceError.Unknown, "Drive's answer could not be read", e)
        }

    private fun fileOf(o: JSONObject) =
        AppDataFile(
            o.getString("id"),
            o.optString("name"),
            o.optString("size").toLongOrNull() ?: 0,
        )

    private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

    private companion object {
        const val SPACE = "appDataFolder"
        const val REASON_BYTES = 4096L
        val JSON = "application/json; charset=UTF-8".toMediaType()
        val OCTETS = "application/octet-stream".toMediaType()
    }
}
