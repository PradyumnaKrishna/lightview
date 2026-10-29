// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.WalkResult
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-memory [MediaSource] whose files and failures tests change between scans.
 * Locators are `/`-separated paths.
 */
class FakeMediaSource : MediaSource {
    private val files = sortedMapOf<String, FakeFile>()

    /** Folders whose listing fails, as when the network drops mid-walk. */
    val unreadableDirs = mutableSetOf<String>()

    /** When set, this file is reported twice, as a misbehaving provider might. */
    var reportTwice: String? = null

    /** When set, the walk throws this after reporting that many entries. */
    var failAfterEntries: Pair<Int, Throwable>? = null

    private val openCount = AtomicInteger()

    val opens: Int get() = openCount.get()

    val failingReads = mutableMapOf<String, SourceError>()

    fun put(locator: String, size: Long = 1_000, modifiedAt: Instant = Instant.parse("2024-01-01T00:00:00Z")) {
        files[locator] = FakeFile(ByteArray(size.toInt()) { (it % 251).toByte() }, modifiedAt)
    }

    fun put(locator: String, bytes: ByteArray, modifiedAt: Instant = Instant.parse("2024-01-01T00:00:00Z")) {
        files[locator] = FakeFile(bytes, modifiedAt)
    }

    fun remove(locator: String) {
        files.remove(locator)
    }

    fun move(from: String, to: String) {
        files[to] = files.remove(from)!!
    }

    override suspend fun walk(visit: suspend (SourceEntry) -> Unit): WalkResult {
        var reported = 0
        val failed = sortedSetOf<String>()
        for ((locator, file) in files) {
            val parent = locator.substringBeforeLast('/', "")
            val blocked = unreadableDirs.firstOrNull { parent == it || parent.startsWith("$it/") }
            if (blocked != null) {
                failed += blocked
                continue
            }
            failAfterEntries?.let { (limit, error) -> if (reported == limit) throw error }
            visit(
                SourceEntry(
                    locator,
                    null,
                    locator.substringAfterLast('/'),
                    parent,
                    file.bytes.size.toLong(),
                    file.modifiedAt,
                    null,
                ),
            )
            reported++
        }
        reportTwice?.let { locator ->
            val file = files.getValue(locator)
            visit(
                SourceEntry(
                    locator,
                    null,
                    locator.substringAfterLast('/'),
                    locator.substringBeforeLast('/', ""),
                    file.bytes.size.toLong(),
                    file.modifiedAt,
                    null,
                ),
            )
        }
        return if (failed.isEmpty()) {
            WalkResult.Complete
        } else {
            WalkResult.Incomplete(
                failed.toList(),
                SourceError.Offline,
            )
        }
    }

    override fun open(locator: String): SourceFile {
        val file = files[locator] ?: throw SourceException(SourceError.NotFound, locator)
        openCount.incrementAndGet()
        return object : SourceFile {
            override val size = file.bytes.size.toLong()

            override fun read(position: Long, dst: ByteBuffer): Int {
                failingReads[locator]?.let { throw SourceException(it, "read failed") }
                if (position >= size) return -1
                val n = minOf(dst.remaining().toLong(), size - position).toInt()
                dst.put(file.bytes, position.toInt(), n)
                return n
            }

            override fun close() = Unit
        }
    }

    private class FakeFile(val bytes: ByteArray, val modifiedAt: Instant)
}
