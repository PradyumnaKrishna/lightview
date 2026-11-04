// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.crypt.Browse
import `in`.onpy.lightview.engine.crypt.CryptConfig
import `in`.onpy.lightview.engine.crypt.CryptFolders
import `in`.onpy.lightview.engine.crypt.CryptKeys
import `in`.onpy.lightview.engine.crypt.CryptSource
import `in`.onpy.lightview.engine.source.DriveSource
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.TokenProvider
import `in`.onpy.lightview.engine.source.check
import java.time.Clock

/**
 * The library's folders and what each reads through. A Drive folder ([KIND_DRIVE]) is
 * read with [DriveSource] and decrypted with [CryptSource], using the one crypt config
 * the user imported, kept in [secrets]. Tests add folders of their own kinds through
 * [sources].
 *
 * @param sources a source for a folder of another kind, or null; tests' fakes.
 */
class Folders internal constructor(
    private val database: CatalogDatabase,
    private val secrets: SecretStore,
    private val tokens: TokenProvider,
    private val clock: Clock,
    private val sources: (kind: String, root: String) -> MediaSource? = { _, _ -> null },
) {
    /** Keys for the kept config, derived once: scrypt is deliberately slow. */
    private var crypt: Pair<CryptConfig, CryptKeys>? = null

    /**
     * Keeps the crypt section of an `rclone.conf` the user imported, encrypted, when
     * Light View can read it. Only that section is kept: Drive access comes from sign-in.
     */
    @Synchronized
    fun importCrypt(text: String): CryptConfig.Parsed =
        CryptConfig.parse(text).also {
            if (it is CryptConfig.Parsed.Valid) {
                secrets.save(it.section)
                crypt = null
            }
        }

    /**
     * Where the user starts picking a folder: the crypt remote's own folder in Drive,
     * found from the kept config, or [Browse.NotFound] when it is not where the config
     * says (then [browseLink]). Blocks on the network, as do the other two.
     */
    fun browseTop(): Browse = cryptFolders()?.top() ?: Browse.NoConfig

    /** Drive folder [id]'s subfolders, names decrypted. */
    fun browse(id: String): Browse = cryptFolders()?.open(id) ?: Browse.NoConfig

    /** The folder a pasted Drive [link] points to. */
    fun browseLink(link: String): Browse =
        cryptFolders()?.let { folders -> CryptFolders.folderIdOf(link)?.let(folders::open) ?: Browse.NotFound }
            ?: Browse.NoConfig

    private fun cryptFolders() =
        cryptKeys()?.let { (config, keys) -> CryptFolders(DriveSource("root", tokens), config, keys) }

    /**
     * Adds Drive folder [folderId], named [name], after listing it once, so a wrong
     * folder or crypt config fails here rather than in the background.
     */
    fun addDrive(folderId: String, name: String): AddFolderResult {
        sourceAt(KIND_DRIVE, folderId).check()?.let { return AddFolderResult.FolderUnreadable(it) }
        return add(KIND_DRIVE, folderId, name)
    }

    /** Adds a folder of [kind] at [root]; tests add their own kinds this way. */
    internal fun add(kind: String, root: String, name: String): AddFolderResult =
        database.transactionWithResult {
            database.librarySourceQueries.byRoot(kind, root).executeAsOneOrNull()?.let {
                return@transactionWithResult AddFolderResult.AlreadyAdded(it)
            }
            database.librarySourceQueries.insert(kind, root, name, clock.millis())
            AddFolderResult.Added(database.librarySourceQueries.lastInsertedId().executeAsOne())
        }

    /**
     * Removes a folder and its catalog entries; the crypt config goes with the last Drive
     * folder. Choices are kept, keyed by content. A running pass skips removed folders.
     */
    @Synchronized
    fun remove(sourceId: Long): RemoveFolderResult {
        val lastDrive =
            database.transactionWithResult<Boolean?> {
                val folder =
                    database.librarySourceQueries.byId(sourceId).executeAsOneOrNull()
                        ?: return@transactionWithResult null
                database.librarySourceQueries.deleteAssetsOf(sourceId)
                database.librarySourceQueries.delete(sourceId)
                folder.kind == KIND_DRIVE &&
                    database.librarySourceQueries
                        .all()
                        .executeAsList()
                        .none { it.kind == KIND_DRIVE }
            } ?: return RemoveFolderResult.NotFound
        if (lastDrive) {
            secrets.delete()
            crypt = null
        }
        return RemoveFolderResult.Removed
    }

    fun sourceOf(sourceId: Long): MediaSource =
        database.librarySourceQueries
            .byId(sourceId)
            .executeAsOneOrNull()
            ?.let { sourceAt(it.kind, it.root) }
            ?: NoAccess

    private fun sourceAt(kind: String, root: String): MediaSource =
        sources(kind, root)
            ?: when (kind) {
                KIND_DRIVE -> {
                    cryptKeys()?.let { (config, keys) ->
                        CryptSource(DriveSource(root, tokens), config, keys)
                    }
                }

                else -> {
                    null
                }
            } ?: NoAccess

    @Synchronized
    private fun cryptKeys(): Pair<CryptConfig, CryptKeys>? =
        crypt ?: secrets
            .load()
            ?.let { text ->
                (CryptConfig.parse(text) as? CryptConfig.Parsed.Valid)?.config?.let { it to CryptKeys.derive(it) }
            }?.also { crypt = it }

    private object NoAccess : MediaSource {
        override val root = SourceDir(id = "", path = "")

        override fun list(dir: SourceDir): Listing = Listing.Failed(SourceError.PermissionRevoked)

        override fun open(locator: String, pattern: ReadPattern): SourceFile =
            throw SourceException(SourceError.PermissionRevoked, "Import the crypt config again")

        override fun probe(locator: String): Presence = Presence.Unknown(SourceError.PermissionRevoked)
    }

    companion object {
        const val KIND_DRIVE = "drive"
    }
}

sealed interface AddFolderResult {
    data class Added(val sourceId: Long) : AddFolderResult

    data class AlreadyAdded(val sourceId: Long) : AddFolderResult

    data class FolderUnreadable(val error: SourceError) : AddFolderResult
}

sealed interface RemoveFolderResult {
    data object Removed : RemoveFolderResult

    data object NotFound : RemoveFolderResult
}

/** No Drive token: until in-app sign-in exists, Drive folders report an expired sign-in. */
internal object SignedOut : TokenProvider {
    override fun token(): String? = null

    override fun invalidate(token: String) = Unit
}
