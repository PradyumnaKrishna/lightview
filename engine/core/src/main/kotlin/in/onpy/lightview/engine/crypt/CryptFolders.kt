// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.crypt

import `in`.onpy.lightview.engine.source.DriveSource
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.SourceError
import java.text.Collator

/**
 * A crypt remote's folders on Drive, for the user to pick one to add: where the remote
 * is, and each folder's subfolders with their names decrypted. Browsing lists folders
 * only, never files, so it costs a request per folder opened.
 *
 * @param drive reads any folder by ID; which folder it was made for does not matter.
 */
class CryptFolders(private val drive: DriveSource, private val config: CryptConfig, keys: CryptKeys) {
    private val names = NameCipher(keys, config)

    /**
     * The remote's own folder, found from [CryptConfig.location] name by name (exact
     * case; with a repeated name, the first Drive lists). [Browse.NotFound] when the path
     * is not there in the signed-in account's Drive, or the config does not say where it
     * is: the user pastes a link then.
     */
    fun top(): Browse {
        val location = config.location ?: return Browse.NotFound
        var id = location.rootFolderId
        for (name in location.path
            .split('/')
            .filter { it.isNotEmpty() }
            .map { it.replace('／', '/') }) {
            id =
                when (val listing = folders(id)) {
                    is Listing.Failed -> return Browse.Failed(listing.error)
                    is Listing.Listed -> listing.dirs.firstOrNull { it.path == name }?.id ?: return Browse.NotFound
                }
        }
        return open(id)
    }

    /**
     * Folder [id]'s subfolders, decrypted and sorted by name. Folders whose names do not
     * decrypt are not the remote's and are left out, as rclone does. Whether the keys fit
     * is not judged here, since a plain folder reached by a link has no encrypted names:
     * adding the folder checks that.
     */
    fun open(id: String): Browse =
        when (val listing = folders(id)) {
            is Listing.Failed -> {
                Browse.Failed(listing.error)
            }

            is Listing.Listed -> {
                Browse.At(
                    id,
                    listing.dirs
                        .mapNotNull { dir -> names.decryptFolder(dir.path)?.let { PickableFolder(dir.id, it) } }
                        .sortedWith(compareBy(Collator.getInstance()) { it.name }),
                )
            }
        }

    /** Folder [id]'s subfolders; an ID not of Drive's shape never reaches a query. */
    private fun folders(id: String): Listing =
        if (DRIVE_ID.matches(id)) drive.folders(id) else Listing.Failed(SourceError.NotFound)

    companion object {
        private val LINK = Regex("""(?:/folders/|[?&]id=)([A-Za-z0-9_-]{10,})""")
        private val ID = Regex("""[A-Za-z0-9_-]{10,}""")

        /** What a Drive ID is made of; anything else would change the query it goes into. */
        private val DRIVE_ID = Regex("""[A-Za-z0-9_-]+""")

        /**
         * The folder ID in a Drive folder link (`…/drive/folders/<id>?usp=…`,
         * `…/open?id=<id>`) or a bare ID; null for anything else.
         */
        fun folderIdOf(link: String): String? {
            val text = link.trim()
            return LINK.find(text)?.groupValues?.get(1) ?: text.takeIf { ID.matches(it) }
        }
    }
}

/** What browsing a folder found. */
sealed interface Browse {
    /** Folder [id] holds [folders]; add it, or open one of them. */
    data class At(val id: String, val folders: List<PickableFolder>) : Browse

    /** The remote's folder is not where the config says, or a link holds no folder ID. */
    data object NotFound : Browse

    /** No crypt config is kept yet: import `rclone.conf` first. */
    data object NoConfig : Browse

    data class Failed(val error: SourceError) : Browse
}

/** A Drive folder of the remote, by its Drive ID and decrypted name. */
data class PickableFolder(val id: String, val name: String)
