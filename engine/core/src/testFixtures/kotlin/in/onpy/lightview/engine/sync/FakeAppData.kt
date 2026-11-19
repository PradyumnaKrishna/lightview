// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import java.io.File
import java.io.InputStream

/** Shared by the devices of one test as one account's app data would be; names need not be unique. */
class FakeAppData : AppData {
    private val files = linkedMapOf<String, Pair<String, ByteArray>>()
    private val properties = mutableMapOf<String, Map<String, String>>()

    /** Every change in order: a file ID written, or removed (true). */
    private val log = mutableListOf<Pair<String, Boolean>>()
    private var nextId = 0

    val names: List<String> get() = synchronized(this) { files.values.map { it.first } }

    @Volatile var bytesRead = 0L
        private set

    val reads: Map<String, Int> get() = synchronized(this) { readCounts.toMap() }
    private val readCounts = mutableMapOf<String, Int>()

    private fun fileOf(id: String, f: Pair<String, ByteArray>) =
        AppDataFile(id, f.first, f.second.size.toLong(), properties[id].orEmpty(), md5(f.second))

    @Synchronized
    override fun list(prefix: String) =
        files
            .filter { it.value.first.startsWith(prefix) }
            .map { (id, f) -> fileOf(id, f) }

    @Synchronized
    override fun isEmpty(except: String) = files.values.all { it.first.startsWith(except) }

    @Synchronized
    override fun startToken() = log.size.toString()

    @Synchronized
    override fun changes(token: String): AppDataChanges {
        val from = token.toInt()
        val to = minOf(from + AppData.CHANGES_PAGE, log.size)
        // As Drive: a file shows once, at its latest change.
        val latest = log.withIndex().associate { (i, change) -> change.first to i }
        val page = (from until to).filter { latest[log[it].first] == it }.map { log[it] }
        val changed = page.filter { !it.second }.mapNotNull { (id, _) -> files[id]?.let { fileOf(id, it) } }
        return AppDataChanges(changed, page.filter { it.second }.map { it.first }, to.toString(), more = to < log.size)
    }

    @Synchronized
    override fun file(id: String) = files[id]?.let { fileOf(id, it) }

    @Synchronized
    override fun read(id: String, most: Long): ByteArray? {
        val bytes = files[id]?.second ?: throw SourceException(SourceError.NotFound, "No file $id")
        if (bytes.size > most) return null
        bytesRead += bytes.size
        readCounts.merge(id, 1, Int::plus)
        return bytes
    }

    @Synchronized
    override fun open(id: String, range: LongRange): InputStream {
        val bytes = files[id]?.second ?: throw SourceException(SourceError.NotFound, "No file $id")
        val part = bytes.copyOfRange(range.first.toInt(), minOf(range.last.toInt() + 1, bytes.size))
        bytesRead += part.size
        return part.inputStream()
    }

    @Synchronized
    override fun create(
        name: String,
        bytes: ByteArray,
        properties: Map<String, String>,
        sent: (bytes: Long) -> Unit,
    ): String = put(name, bytes, properties).also { sent(bytes.size.toLong()) }

    @Synchronized
    override fun create(
        name: String,
        content: File,
        properties: Map<String, String>,
        sent: (bytes: Long) -> Unit,
    ): String = create(name, content.readBytes(), properties, sent)

    private fun put(name: String, bytes: ByteArray, properties: Map<String, String>): String {
        val id = "f${nextId++}"
        files[id] = name to bytes
        this.properties[id] = properties
        log += id to false
        return id
    }

    @Synchronized
    override fun setProperties(id: String, properties: Map<String, String>) {
        if (id !in files) throw SourceException(SourceError.NotFound, "No file $id")
        // As Drive does: the keys given are set, the others keep their values.
        this.properties[id] = this.properties[id].orEmpty() + properties
        log += id to false
    }

    @Synchronized
    override fun update(id: String, bytes: ByteArray, properties: Map<String, String>) {
        val file = files[id] ?: throw SourceException(SourceError.NotFound, "No file $id")
        files[id] = file.first to bytes
        this.properties[id] = this.properties[id].orEmpty() + properties
        log += id to false
    }

    @Synchronized
    override fun delete(id: String) {
        files.remove(id) ?: throw SourceException(SourceError.NotFound, "No file $id")
        log += id to true
    }

    @Volatile var free: Long? = 15L shl 30

    override fun freeSpace() = free

    /** Swaps two files' contents behind the devices' backs, as an attacker with the account could. */
    @Synchronized
    fun swap(a: String, b: String) {
        val first = files.getValue(a)
        val second = files.getValue(b)
        files[a] = first.first to second.second
        files[b] = second.first to first.second
        log += a to false
        log += b to false
    }
}

private fun md5(bytes: ByteArray): String =
    java.security.MessageDigest
        .getInstance("MD5")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
