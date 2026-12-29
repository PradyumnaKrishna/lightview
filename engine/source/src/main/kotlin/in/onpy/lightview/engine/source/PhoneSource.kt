// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import `in`.onpy.lightview.engine.common.EngineInternal
import java.time.Instant

/**
 * The phone's own photos and videos as Android's media store indexes them. Methods block on the
 * store and throw [SourceException] when it refuses or fails ([SourceError.PermissionRevoked] once
 * access is withdrawn).
 */
interface PhoneMedia {
    /** Anything but [PhoneAccess.Full] reads only part of the store: what isn't listed may still be there. */
    val access: PhoneAccess

    /** Each external volume by name; a volume's version changes when Android rebuilds its index. */
    fun volumes(): Map<String, Volume>

    /** Every folder holding media, as relative paths without the trailing slash (`"DCIM/Camera"`). */
    fun folders(): Set<String>

    fun files(folder: String): List<PhoneFile>

    /** Files added or changed on [volume] after [generation]. */
    fun changedSince(volume: String, generation: Long): List<PhoneFile>

    /** Every file's ID, in one query. */
    fun ids(): Set<Long>

    fun count(): Long

    fun find(id: Long): PhoneFile?

    fun open(id: Long): SourceFile

    /**
     * The files in Android's trash, each with when Android deletes it; empty once access is gone, as there is nothing
     * to show then. Null when the store refused or didn't answer.
     */
    fun trashed(): Map<Long, Instant>?
}

enum class PhoneAccess { Full, Partial, None }

/** Which way the user moves phone files: into Android's trash, back out of it, or out of it for good. */
enum class TrashMove { ToTrash, Restore, Delete }

/** A phone file as the platform's trash request names it. */
data class PhoneItem(val id: Long, val kind: MediaKind)

data class Volume(val version: String, val generation: Long)

data class PhoneFile(
    val id: Long,
    val name: String,
    val folder: String,
    val size: Long,
    val modifiedAt: Instant,
    val mimeType: String?,
    val volume: String,
)

/**
 * Folders are their paths, so a folder renamed on the phone is a new folder. Locators are the store's
 * IDs, which survive renames and moves. The feed follows the store's generations; it can't tell what
 * was removed, so when fewer files are there than it expects it says so ([Changes.Read.removed]), and
 * [present] lists every ID for the files no longer there to be probed.
 */
class PhoneSource(private val media: PhoneMedia) :
    MediaSource,
    ChangeFeed {
    override val root = SourceDir("", "")

    val access: PhoneAccess get() = media.access

    private val folders by lazy { media.folders() }

    override fun list(dir: SourceDir): Listing =
        answer(Listing::Failed) {
            val prefix = if (dir.path.isEmpty()) "" else "${dir.path}/"
            val below =
                folders
                    .filter { it.startsWith(prefix) && it != dir.path }
                    .mapTo(sortedSetOf()) { prefix + it.removePrefix(prefix).substringBefore('/') }
            Listing.Listed(
                files = if (dir.path.isEmpty()) emptyList() else media.files(dir.path).map { it.entry() },
                dirs = below.map { SourceDir(it, it) },
            )
        }

    override fun open(locator: String, pattern: ReadPattern): SourceFile = media.open(idOf(locator))

    override fun probe(locator: String): Presence =
        answer(Presence::Unknown) {
            when {
                media.find(idOf(locator)) != null -> Presence.Present
                media.access != PhoneAccess.Full -> Presence.Unknown(SourceError.PermissionRevoked)
                else -> Presence.Gone
            }
        }

    override fun cursor(): FeedCursor =
        answer(FeedCursor::Failed) {
            FeedCursor.At(Cursor(media.volumes(), media.count()).text)
        }

    override fun changesSince(cursor: String): Changes =
        answer(Changes::Failed) {
            val then = Cursor.of(cursor) ?: return@answer Changes.Expired
            val volumes = media.volumes()
            if (volumes.mapValues { it.value.version } != then.volumes.mapValues { it.value.version }) {
                return@answer Changes.Expired
            }
            val changed = then.volumes.flatMap { (name, volume) -> media.changedSince(name, volume.generation) }
            val count = media.count()
            val folders =
                changed
                    .filter { it.folder.isNotEmpty() }
                    .flatMapTo(sortedSetOf()) { file ->
                        file.folder
                            .split('/')
                            .runningReduce { path, name -> "$path/$name" }
                    }.map {
                        Change.Folder(
                            SourceDir(it, it.substringAfterLast('/')),
                            listOf(it.substringBeforeLast('/', "")),
                        )
                    }
            Changes.Read(
                folders +
                    changed.map {
                        Change.File(locatorOf(it.id), it.name, it.size, it.modifiedAt, it.mimeType, listOf(it.folder))
                    },
                Cursor(volumes, count).text,
                // Any changed file may be newly visible (out of the trash, no longer pending) without
                // being added since, so only fewer than all of them can't hide a removal. A false
                // alarm costs one look at every ID, which hides nothing still there.
                removed = count < then.count + changed.size,
            )
        }

    /** Every file's locator, a complete listing; null when the store refused. */
    fun present(): Set<String>? =
        try {
            media.ids().mapTo(HashSet(), ::locatorOf)
        } catch (_: SourceException) {
            null
        }

    private fun PhoneFile.entry() = locatorOf(id).let { SourceEntry(it, name, folder, size, modifiedAt, mimeType) }

    private inline fun <T> answer(failed: (SourceError) -> T, read: () -> T): T =
        try {
            read()
        } catch (e: SourceException) {
            failed(e.error)
        }

    /** `count` then one `volume:version:generation` per line; names and versions hold no ':' or newline. */
    private class Cursor(val volumes: Map<String, Volume>, val count: Long) {
        val text: String
            get() =
                (listOf(count.toString()) + volumes.map { (name, v) -> "$name:${v.version}:${v.generation}" })
                    .joinToString("\n")

        companion object {
            fun of(text: String): Cursor? {
                val lines = text.lines()
                val count = lines.first().toLongOrNull() ?: return null
                val volumes =
                    lines.drop(1).associate { line ->
                        val parts = line.split(':')
                        if (parts.size != 3) return null
                        parts[0] to Volume(parts[1], parts[2].toLongOrNull() ?: return null)
                    }
                return Cursor(volumes, count)
            }
        }
    }

    @EngineInternal
    companion object {
        /** A phone file's locator is its media store ID, written as a number. */
        fun idOf(locator: String): Long = locator.toLong()

        fun locatorOf(id: Long): String = id.toString()
    }
}
