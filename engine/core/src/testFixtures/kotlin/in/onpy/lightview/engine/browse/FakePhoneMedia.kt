// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse

import `in`.onpy.lightview.engine.browse.PhoneDisplay
import `in`.onpy.lightview.engine.browse.PhoneShown
import `in`.onpy.lightview.engine.source.PhoneAccess
import `in`.onpy.lightview.engine.source.PhoneFile
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.Volume
import java.nio.ByteBuffer
import java.time.Instant

/** A media store on one volume, keeping generations as Android's does. */
class FakePhoneMedia :
    PhoneMedia,
    PhoneDisplay {
    private class Stored(val file: PhoneFile, val bytes: ByteArray, val modifiedIn: Long)

    private val stored = sortedMapOf<Long, Stored>()
    private var generation = 0L
    private var nextId = 1L

    var version = "1"

    /** IDs the user picked while access is partial; null for full access. */
    var picked: Set<Long>? = null

    var refused = false

    /** Null as a store that refuses the trash read. */
    var inTrash: Map<Long, Instant>? = emptyMap()

    /** Each file's size upright, as [shown] gives it; 4000×3000 for one not set. */
    val sizes = mutableMapOf<Long, Pair<Int, Int>>()

    /** [PhoneAccess.Partial] while [picked] is set; with [PhoneAccess.None] it lists nothing, as Android does. */
    override var access = PhoneAccess.Full
        get() = if (field == PhoneAccess.Full && picked != null) PhoneAccess.Partial else field

    fun add(folder: String, name: String, bytes: ByteArray = ByteArray(100)): Long {
        val id = nextId++
        put(PhoneFile(id, name, folder, bytes.size.toLong(), at(), "image/jpeg", VOLUME), bytes)
        return id
    }

    fun change(id: Long, bytes: ByteArray) {
        val file = stored.getValue(id).file
        put(file.copy(size = bytes.size.toLong(), modifiedAt = at()), bytes)
    }

    fun remove(id: Long) {
        stored.remove(id)
        generation++
    }

    private fun put(file: PhoneFile, bytes: ByteArray) {
        stored[file.id] = Stored(file, bytes, ++generation)
    }

    private fun at() = Instant.ofEpochSecond(1_700_000_000 + generation)

    private fun visible(): List<Stored> {
        if (refused) throw SourceException(SourceError.PermissionRevoked, "refused")
        if (access == PhoneAccess.None) return emptyList()
        return stored.values.filter { picked?.contains(it.file.id) ?: true }
    }

    override fun volumes() = mapOf(VOLUME to Volume(version, generation))

    override fun folders() = visible().mapTo(HashSet()) { it.file.folder }

    override fun files(folder: String) = visible().filter { it.file.folder == folder }.map { it.file }

    override fun changedSince(volume: String, generation: Long) =
        visible().filter { it.modifiedIn > generation }.map { it.file }

    override fun ids() = visible().mapTo(HashSet()) { it.file.id }

    override fun count() = visible().size.toLong()

    override fun find(id: Long) = visible().firstOrNull { it.file.id == id }?.file

    override fun thumbnail(id: Long, side: Int, orientation: Int?, frontCamera: Boolean): ByteArray? = null

    override fun shown(id: Long): PhoneShown? {
        val file = visible().firstOrNull { it.file.id == id }?.file ?: return null
        val (width, height) = sizes[id] ?: (4000 to 3000)
        val path = "/phone/${file.folder}/${file.name}".takeIf { inTrash?.contains(id) != true }
        return PhoneShown(path, width, height, video = false)
    }

    override fun link(id: Long) = "phone:$id"

    override fun trashed(): Map<Long, Instant>? = if (access == PhoneAccess.Full) inTrash else emptyMap()

    override fun open(id: Long): SourceFile {
        val bytes =
            visible().firstOrNull { it.file.id == id }?.bytes ?: throw SourceException(SourceError.NotFound, "gone")
        return object : SourceFile {
            override val size = bytes.size.toLong()

            override fun read(position: Long, dst: ByteBuffer): Int {
                if (position >= size) return -1
                val n = minOf(dst.remaining().toLong(), size - position).toInt()
                dst.put(bytes, position.toInt(), n)
                return n
            }

            override fun close() = Unit
        }
    }

    companion object {
        const val VOLUME = "external_primary"
    }
}
