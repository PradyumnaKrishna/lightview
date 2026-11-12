// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceEntry
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Another [ids] prefix gives the same files new locators, as Drive gives files uploaded again. */
class FakeMediaSource(private val ids: String = "") : MediaSource {
    private val files = sortedMapOf<String, FakeFile>()

    /** Folders whose listing fails on their own while the rest of the source answers. */
    val unreadableDirs = mutableSetOf<String>()

    var failListing: Throwable? = null

    val listed = mutableListOf<String>()

    private val openCount = AtomicInteger()

    val opens: Int get() = openCount.get()

    private val readCount = AtomicLong()

    val bytesRead: Long get() = readCount.get()

    val failingReads = mutableMapOf<String, SourceError>()

    val crashingReads = mutableSetOf<String>()

    /**
     * Answers this many more listings, probes and opens, then throws [SimulatedCrash]: each
     * follows a commit, so this kills the process between two.
     */
    var killAfter: Int? = null

    var steps = 0
        private set

    private fun step() {
        killAfter?.let {
            if (it <= 0) {
                killAfter = null
                throw SimulatedCrash()
            }
            killAfter = it - 1
        }
        steps++
    }

    /** Bytes differ per locator, as real files' do. */
    fun put(locator: String, size: Long = 1_000, modifiedAt: Instant = Instant.parse("2024-01-01T00:00:00Z")) {
        val seed = locator.hashCode()
        files[locator] = FakeFile(ByteArray(size.toInt()) { ((it + seed) % 251).toByte() }, modifiedAt)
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

    override val root = SourceDir(id = "", path = "")

    /** Folders come from the files' paths; an [unreadableDirs] folder fails with [down] or Offline. */
    override fun list(dir: SourceDir): Listing {
        failListing?.let { throw it }
        step()
        down?.let { return Listing.Failed(it) }
        if (unreadableDirs.any { dir.path == it || dir.path.startsWith("$it/") }) {
            return Listing.Failed(SourceError.Unknown)
        }
        listed += dir.path
        val prefix = if (dir.path.isEmpty()) "" else "${dir.path}/"
        val entries = mutableListOf<SourceEntry>()
        val dirs = sortedSetOf<String>()
        for ((locator, file) in files) {
            if (!locator.startsWith(prefix) || locator in unlisted) continue
            val rest = locator.removePrefix(prefix)
            if ('/' in rest) {
                dirs += prefix + rest.substringBefore('/')
            } else {
                entries +=
                    SourceEntry(ids + locator, null, rest, dir.path, file.bytes.size.toLong(), file.modifiedAt, null)
            }
        }
        return Listing.Listed(entries, dirs.map { SourceDir(it, it) })
    }

    var down: SourceError? = null

    override fun open(locator: String, pattern: ReadPattern): SourceFile {
        step()
        val file = fileAt(locator) ?: throw SourceException(SourceError.NotFound, locator)
        openCount.incrementAndGet()
        return object : SourceFile {
            override val size = file.bytes.size.toLong()

            override fun read(position: Long, dst: ByteBuffer): Int {
                failingReads[locator]?.let { throw SourceException(it, "read failed") }
                if (locator in crashingReads) throw SimulatedCrash()
                if (position >= size) return -1
                val n = minOf(dst.remaining().toLong(), size - position).toInt()
                dst.put(file.bytes, position.toInt(), n)
                readCount.addAndGet(n.toLong())
                return n
            }

            override fun close() = Unit
        }
    }

    var probesDown: SourceError? = null

    val unlisted = mutableSetOf<String>()

    override fun probe(locator: String): Presence {
        step()
        (probesDown ?: down)?.let { return Presence.Unknown(it) }
        return if (fileAt(locator) != null) Presence.Present else Presence.Gone
    }

    private fun fileAt(locator: String): FakeFile? =
        if (locator.startsWith(ids)) files[locator.removePrefix(ids)] else null

    /** An [Error], so no parser or processor catches it. */
    class SimulatedCrash : Error("simulated crash")

    private class FakeFile(val bytes: ByteArray, val modifiedAt: Instant)
}
