// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.crypt

import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceFile

/**
 * An rclone crypt remote over [inner], which serves the ciphertext: listings show plain
 * names, paths and sizes, and opened files read as plaintext. Locators are [inner]'s,
 * unchanged (over Drive, file IDs), so nothing needs encrypting to open a file.
 *
 * Entries that are not this remote's (a name that does not decrypt, a size no crypt file
 * has) are left out of listings, as rclone does. A listing where nothing decrypts fails
 * with [SourceError.KeyMismatch] instead: with the wrong keys every name is "not ours",
 * and an empty listing would hide the whole library.
 */
class CryptSource(private val inner: MediaSource, config: CryptConfig, keys: CryptKeys = CryptKeys.derive(config)) :
    MediaSource {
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

    /** Holds the inner id and path, so the inner folder can be rebuilt. */
    private fun handle(dir: SourceDir) = "${dir.id}\n${dir.path}"

    private fun innerDir(dir: SourceDir) = dir.id.split('\n', limit = 2).let { (id, path) -> SourceDir(id, path) }
}
