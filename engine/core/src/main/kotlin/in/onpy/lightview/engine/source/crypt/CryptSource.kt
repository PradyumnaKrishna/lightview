// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt
import `in`.onpy.lightview.engine.source.Change
import `in`.onpy.lightview.engine.source.ChangeFeed
import `in`.onpy.lightview.engine.source.Changes
import `in`.onpy.lightview.engine.source.FeedCursor
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceFile

/**
 * Locators are [inner]'s, so nothing needs encrypting to open a file. Entries that don't decrypt are left out, as
 * rclone does, but a listing where nothing decrypts fails with [SourceError.KeyMismatch]: with the wrong keys, an
 * empty listing would hide the whole library.
 */
class CryptSource(private val inner: MediaSource, config: CryptConfig, keys: CryptKeys = CryptKeys.derive(config)) :
    MediaSource,
    ChangeFeed {
    private val names = NameCipher(keys, config)
    private val content = ContentCipher(keys)

    override val root = SourceDir(handle(inner.root), "")

    override fun list(dir: SourceDir): Listing =
        when (val listing = inner.list(innerDir(dir))) {
            is Listing.Failed -> {
                listing
            }

            is Listing.Listed -> {
                val files =
                    listing.files.mapNotNull { entry ->
                        val name = names.decryptName(entry.name) ?: return@mapNotNull null
                        val size = content.plainSize(entry.size) ?: return@mapNotNull null
                        entry.copy(name = name, parentPath = dir.path, size = size, mimeType = null)
                    }
                val dirs =
                    listing.dirs.mapNotNull { child ->
                        val name = names.decryptFolder(child.path.substringAfterLast('/')) ?: return@mapNotNull null
                        SourceDir(handle(child), if (dir.path.isEmpty()) name else "${dir.path}/$name")
                    }
                val anything = listing.files.isNotEmpty() || listing.dirs.isNotEmpty()
                if (anything && files.isEmpty() && dirs.isEmpty()) {
                    Listing.Failed(SourceError.KeyMismatch)
                } else {
                    Listing.Listed(files, dirs, listing.complete)
                }
            }
        }

    override fun open(locator: String, pattern: ReadPattern): SourceFile = content.open(inner.open(locator, pattern))

    override fun probe(locator: String): Presence = inner.probe(locator)

    override fun cursor(): FeedCursor = (inner as? ChangeFeed)?.cursor() ?: FeedCursor.NoFeed

    override fun changesSince(cursor: String): Changes {
        val feed = inner as? ChangeFeed ?: return Changes.Expired
        return when (val read = feed.changesSince(cursor)) {
            is Changes.Read -> read.copy(changes = read.changes.map(::decrypt))
            else -> read
        }
    }

    private fun decrypt(change: Change): Change =
        when (change) {
            is Change.File -> {
                val name = names.decryptName(change.name)
                val size = content.plainSize(change.size)
                if (name == null || size == null) {
                    Change.Removed(change.locator)
                } else {
                    change.copy(name = name, size = size, mimeType = null)
                }
            }

            is Change.Folder -> {
                names.decryptFolder(change.dir.path)?.let {
                    Change.Folder(SourceDir(handle(change.dir), it), change.parents)
                } ?: Change.Removed(change.dir.id)
            }

            is Change.Removed -> {
                change
            }
        }

    /** Holds the inner id and path, so the inner folder can be rebuilt. */
    private fun handle(dir: SourceDir) = "${dir.id}\n${dir.path}"

    private fun innerDir(dir: SourceDir) = dir.id.split('\n', limit = 2).let { (id, path) -> SourceDir(id, path) }
}
