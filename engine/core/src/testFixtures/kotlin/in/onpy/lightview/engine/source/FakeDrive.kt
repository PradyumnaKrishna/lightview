// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Instant

/**
 * A local stand-in for the Drive REST API (v3), serving [folder] as a Drive tree: enough
 * of `files.list`, `files.get` and `alt=media` with ranges for [DriveSource]. Files and
 * folders get stable IDs; the folder itself is `root`. Requests need [token].
 *
 * @property pageSize entries per page, small to exercise paging.
 */
class FakeDrive(
    private val folder: File,
    val token: String = "token",
    private val pageSize: Int = 3,
    address: InetSocketAddress = InetSocketAddress("127.0.0.1", 0),
) : AutoCloseable {
    private val ids = mutableMapOf<String, File>("root" to folder)

    /** Extra parents, listed first, as files from before Drive's single-parent rule may have. */
    private val extraParents = mutableMapOf<String, List<String>>()
    private val server = HttpServer.create(address, 0)

    val failures = ArrayDeque<Pair<Int, String>>()

    var ignoreRanges = false

    var mediaDelayMillis = 0L

    var requests = 0
        private set

    val api: String get() = "http://127.0.0.1:${server.address.port}/drive/v3"

    init {
        folder
            .walk()
            .drop(1)
            .sortedBy { it.path }
            .forEachIndexed { i, file -> ids["id$i"] = file }
        server.createContext("/drive/v3/files") { exchange -> exchange.use { serve(it) } }
        server.createContext("/drive/v3/about") { exchange ->
            exchange.use {
                reply(
                    it,
                    200,
                    JSONObject().put("user", JSONObject().put("emailAddress", EMAIL)).toString(),
                )
            }
        }
        server.start()
    }

    private fun idOf(file: File) = ids.entries.first { it.value == file }.key

    fun id(path: String): String = idOf(folder.resolve(path))

    /** Keeps the ID, as Drive does. */
    fun move(from: String, to: String) {
        val id = idOf(folder.resolve(from))
        val target = folder.resolve(to).apply { parentFile.mkdirs() }
        check(folder.resolve(from).renameTo(target))
        target.parentFile.let { dir ->
            generateSequence(dir) { it.parentFile }.takeWhile { it != folder }.forEach { d ->
                if (ids.values.none { it == d }) ids["id${ids.size}"] = d
            }
        }
        ids[id] = target
    }

    fun addParent(path: String, parent: String) {
        val id = id(path)
        extraParents[id] = extraParents[id].orEmpty() + id(parent)
    }

    private fun serve(exchange: HttpExchange) {
        requests++
        if (exchange.requestHeaders.getFirst("Authorization") != "Bearer $token") return reply(exchange, 401, "{}")
        failures.removeFirstOrNull()?.let { (status, reason) ->
            return reply(exchange, status, """{"error":{"errors":[{"reason":"$reason"}]}}""")
        }
        val params =
            exchange.requestURI.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
                URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to
                    URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
            }
        val id =
            exchange.requestURI.path
                .removePrefix("/drive/v3/files")
                .removePrefix("/")
        if (id.isEmpty()) return list(exchange, params)
        val file = ids[id] ?: return reply(exchange, 404, "{}")
        if (params["alt"] == "media") return media(exchange, file)
        val parents =
            if (file == folder) JSONArray() else JSONArray(extraParents[id].orEmpty() + idOf(file.parentFile))
        reply(
            exchange,
            200,
            JSONObject()
                .put("id", id)
                .put("size", file.length().toString())
                .put("trashed", false)
                .put("parents", parents)
                .toString(),
        )
    }

    private fun list(exchange: HttpExchange, params: Map<String, String>) {
        val parentId = Regex("'([^']*)' in parents").find(params.getValue("q"))!!.groupValues[1]
        val parent = ids[parentId] ?: return reply(exchange, 404, "{}")
        val children = parent.listFiles()!!.sortedBy { it.name }
        val start = params["pageToken"]?.toInt() ?: 0
        val page = children.drop(start).take(pageSize)
        val json = JSONObject().put("files", JSONArray(page.map(::describe)))
        if (start + pageSize < children.size) json.put("nextPageToken", (start + pageSize).toString())
        reply(exchange, 200, json.toString())
    }

    private fun describe(file: File) =
        JSONObject()
            .put("id", idOf(file))
            .put("name", file.name)
            .put("mimeType", if (file.isDirectory) "application/vnd.google-apps.folder" else "application/octet-stream")
            .put("modifiedTime", Instant.ofEpochMilli(file.lastModified()).toString())
            .apply { if (file.isFile) put("size", file.length().toString()) }

    private fun media(exchange: HttpExchange, file: File) {
        Thread.sleep(mediaDelayMillis)
        val bytes = file.readBytes()
        val range =
            exchange.requestHeaders
                .getFirst("Range")
                ?.removePrefix("bytes=")
                ?.split('-')
        val from = range?.get(0)?.toInt() ?: 0
        val until =
            range
                ?.get(1)
                ?.toInt()
                ?.plus(1)
                ?.coerceAtMost(bytes.size) ?: bytes.size
        exchange.sendResponseHeaders(if (range == null) 200 else 206, (until - from).toLong())
        exchange.responseBody.write(bytes, from, until - from)
    }

    private fun reply(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    override fun close() = server.stop(0)

    companion object {
        const val EMAIL = "user@example.com"
    }
}
