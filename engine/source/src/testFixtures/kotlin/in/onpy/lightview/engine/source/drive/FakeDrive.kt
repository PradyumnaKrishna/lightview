// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import `in`.onpy.lightview.engine.source.check
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Instant

/** Enough of the Drive v3 REST API for [DriveSource]; the folder itself is My Drive, whose ID `root` stands for. */
class FakeDrive(
    private val folder: File,
    val token: String = "token",
    private val pageSize: Int = 3,
    address: InetSocketAddress = InetSocketAddress("127.0.0.1", 0),
) : AutoCloseable {
    private val ids = mutableMapOf<String, File>(MY_DRIVE to folder, "root" to folder)

    /** Extra parents, listed first, as files from before Drive's single-parent rule may have. */
    private val extraParents = mutableMapOf<String, List<String>>()
    private val server = HttpServer.create(address, 0)

    /** Folders by path that others shared with the account, and those that are shared drives' tops. */
    var sharedWithMe = emptyList<String>()

    var sharedDrives = emptyList<String>()

    val failures = ArrayDeque<Pair<Int, String>>()

    var ignoreRanges = false

    /** The shared drive every file is in, whose changes are told only to who asks for it by this ID. */
    var sharedDrive: String? = null

    var mediaDelayMillis = 0L

    var requests = 0
        private set

    /** False for a folder another account shares with this one. */
    var ownedByMe = true

    /** Another link for the account's picture than this server's own. */
    var photoLink: String? = null

    val api: String get() = "http://127.0.0.1:${server.address.port}/drive/v3"

    init {
        folder
            .walk()
            .drop(1)
            .sortedBy { it.path }
            .forEachIndexed { i, file -> ids["id$i"] = file }
        server.createContext("/drive/v3/files") { exchange -> exchange.use { serve(it) } }
        server.createContext("/drive/v3/changes") { exchange -> exchange.use { serveChanges(it) } }
        server.createContext("/drive/v3/drives") { exchange ->
            exchange.use { reply(it, 200, page("drives", sharedDrives.map(folder::resolve), params(it))) }
        }
        server.createContext("/drive/v3/about") { exchange ->
            exchange.use {
                reply(
                    it,
                    200,
                    JSONObject()
                        .put(
                            "user",
                            JSONObject().put("emailAddress", EMAIL).put(
                                "photoLink",
                                photoLink ?: "$api/photo=s64",
                            ),
                        ).toString(),
                )
            }
        }
        server.createContext("/drive/v3/photo") { exchange -> exchange.use { reply(it, 200, it.requestURI.path) } }
        server.start()
    }

    private fun idOf(file: File) = ids.entries.first { it.value == file }.key

    fun id(path: String): String = idOf(folder.resolve(path))

    /** Keeps the ID, as Drive does. */
    fun move(from: String, to: String) {
        val id = idOf(folder.resolve(from))
        val target = folder.resolve(to).apply { parentFile.mkdirs() }
        check(folder.resolve(from).renameTo(target))
        placeFolders(target.parentFile)
        ids[id] = target
        changed(id)
    }

    fun add(path: String, bytes: ByteArray) {
        val file = folder.resolve(path).apply { parentFile.mkdirs() }
        file.writeBytes(bytes)
        placeFolders(file.parentFile)
        val id = newId()
        ids[id] = file
        changed(id)
    }

    fun remove(path: String) {
        val id = id(path)
        check(folder.resolve(path).delete())
        ids.remove(id)
        changed(id)
    }

    fun expireCursors() {
        oldestCursor = changes.size
    }

    /** A cursor is a position in this log. */
    private val changes = mutableListOf<String>()

    private var oldestCursor = 0

    private fun changed(id: String) {
        changes += id
    }

    private fun newId() = generateSequence(ids.size) { it + 1 }.map { "id$it" }.first { it !in ids }

    private fun serveChanges(exchange: HttpExchange) {
        requests++
        if (exchange.requestHeaders.getFirst("Authorization") != "Bearer $token") return reply(exchange, 401, "{}")
        failures.removeFirstOrNull()?.let { (status, reason) ->
            return reply(exchange, status, """{"error":{"errors":[{"reason":"$reason"}]}}""")
        }
        val changes = if (params(exchange)["driveId"] == sharedDrive) changes else emptyList()
        if (exchange.requestURI.path.endsWith("/startPageToken")) {
            return reply(exchange, 200, JSONObject().put("startPageToken", changes.size.toString()).toString())
        }
        val start = params(exchange).getValue("pageToken").toInt()
        if (start < oldestCursor) {
            return reply(exchange, 400, """{"error":{"errors":[{"reason":"invalid","location":"pageToken"}]}}""")
        }
        val page =
            changes.drop(start).take(pageSize).map { id ->
                val change = JSONObject().put("fileId", id)
                val file = ids[id]
                if (file == null) {
                    change.put("removed", true)
                } else {
                    change.put("removed", false).put(
                        "file",
                        describe(file).put("trashed", false).put("parents", JSONArray(listOf(idOf(file.parentFile)))),
                    )
                }
            }
        val json = JSONObject().put("changes", JSONArray(page))
        if (start + pageSize < changes.size) {
            json.put("nextPageToken", (start + pageSize).toString())
        } else {
            json.put("newStartPageToken", changes.size.toString())
        }
        reply(exchange, 200, json.toString())
    }

    private fun params(exchange: HttpExchange): Map<String, String> =
        exchange.requestURI.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to
                URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
        }

    private fun placeFolders(dir: File) {
        generateSequence(dir) { it.parentFile }
            .takeWhile { it != folder }
            .toList()
            .asReversed()
            .forEach { d ->
                if (ids.values.none { it == d }) {
                    val id = newId()
                    ids[id] = d
                    changed(id)
                }
            }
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
        val params = params(exchange)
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
                .put("id", idOf(file))
                .put("name", file.name)
                .put("size", file.length().toString())
                .put("trashed", false)
                .put("parents", parents)
                .putOpt("driveId", sharedDrive)
                .put("ownedByMe", ownedByMe && sharedDrive == null)
                .toString(),
        )
    }

    private fun list(exchange: HttpExchange, params: Map<String, String>) {
        if ("sharedWithMe = true" in params.getValue("q")) {
            return reply(exchange, 200, page("files", sharedWithMe.map(folder::resolve), params))
        }
        val parentId = Regex("'([^']*)' in parents").find(params.getValue("q"))!!.groupValues[1]
        val parent = ids[parentId] ?: return reply(exchange, 404, "{}")
        reply(exchange, 200, page("files", parent.listFiles()!!.sortedBy { it.name }, params))
    }

    private fun page(list: String, files: List<File>, params: Map<String, String>): String {
        val start = params["pageToken"]?.toInt() ?: 0
        val json = JSONObject().put(list, JSONArray(files.drop(start).take(pageSize).map(::describe)))
        if (start + pageSize < files.size) json.put("nextPageToken", (start + pageSize).toString())
        return json.toString()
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
        const val MY_DRIVE = "myDrive"

        const val EMAIL = "user@example.com"
    }
}
