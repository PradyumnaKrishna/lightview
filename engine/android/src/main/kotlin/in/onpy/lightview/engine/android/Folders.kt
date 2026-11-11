// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.crypt.ConfigCheck
import `in`.onpy.lightview.engine.crypt.CryptConfig
import `in`.onpy.lightview.engine.crypt.CryptKeys
import `in`.onpy.lightview.engine.crypt.CryptSource
import `in`.onpy.lightview.engine.crypt.NameCipher
import `in`.onpy.lightview.engine.source.Browse
import `in`.onpy.lightview.engine.source.DRIVE_API
import `in`.onpy.lightview.engine.source.DriveFolders
import `in`.onpy.lightview.engine.source.DriveLocation
import `in`.onpy.lightview.engine.source.DriveSource
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Nesting
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.TokenProvider
import `in`.onpy.lightview.engine.source.check

/**
 * The library's folders and what each reads through: a plain Drive folder
 * ([KIND_DRIVE]) with [DriveSource], an rclone crypt one ([KIND_CRYPT]) decrypted with
 * [CryptSource] as well, using the one crypt config the user imported, kept in
 * [secrets]. Tests add folders of their own kinds through [sources].
 *
 * @param sources a source for a folder of another kind, or null; tests' fakes.
 */
class Folders internal constructor(
    private val database: CatalogDatabase,
    private val secrets: SecretStore,
    private val tokens: TokenProvider,
    private val sources: (kind: String, root: String) -> MediaSource? = { _, _ -> null },
    private val driveApi: String = DRIVE_API,
) {
    /** Keys for the kept config, derived once: scrypt is deliberately slow. */
    private var crypt: Pair<CryptConfig, CryptKeys>? = null

    /**
     * Keeps the crypt section of an `rclone.conf` the user imported, encrypted, when
     * Light View can read it and it opens the library's encrypted folders: a config with
     * other passwords would make every file in them read as unreadable, so it is refused
     * with the reason and the kept one stays. Only that section is kept: Drive access
     * comes from sign-in. Blocks on the network when encrypted folders exist.
     */
    @Synchronized
    fun importCrypt(text: String): CryptConfig.Parsed {
        val parsed = CryptConfig.parse(text)
        if (parsed !is CryptConfig.Parsed.Valid) return parsed
        refusal(parsed.config)?.let { return CryptConfig.Parsed.Invalid(it) }
        secrets.save(parsed.section)
        crypt = null
        return parsed
    }

    /** Why [config] can't be the library's, or null when it opens each encrypted folder ([ConfigCheck]). */
    private fun refusal(config: CryptConfig): String? {
        val keys = CryptKeys.derive(config)
        for (folder in database.librarySourceQueries
            .all()
            .executeAsList()
            .filter { it.kind == KIND_CRYPT }) {
            when (val check = ConfigCheck.of(config, DriveSource(folder.root, tokens, driveApi), keys)) {
                ConfigCheck.Opens -> {
                    Unit
                }

                ConfigCheck.DoesNotOpen -> {
                    return "This config doesn't open the files in ${folder.display_name}: " +
                        "its passwords or name settings are not the ones they were encrypted with."
                }

                is ConfigCheck.CantCheck -> {
                    return "Couldn't check this config against ${folder.display_name} (${check.error.name}). " +
                        "Try again when online."
                }
            }
        }
        return null
    }

    /** Blocks on the network, as do the other browse calls. */
    fun browseTop(encryption: Encryption): Browse = browser(encryption)?.top() ?: Browse.NoConfig

    fun browse(id: String, encryption: Encryption): Browse = browser(encryption)?.open(id) ?: Browse.NoConfig

    fun browseLink(link: String, encryption: Encryption): Browse =
        browser(encryption)?.let { folders -> DriveFolders.folderIdOf(link)?.let(folders::open) ?: Browse.NotFound }
            ?: Browse.NoConfig

    private fun browser(encryption: Encryption): DriveFolders? {
        val drive = DriveSource("root", tokens, driveApi)
        return when (encryption) {
            Encryption.None -> {
                DriveFolders(drive, DriveLocation.PLAIN)
            }

            Encryption.RcloneCrypt -> {
                cryptKeys()?.let { (config, keys) ->
                    DriveFolders(drive, config.location, NameCipher(keys, config)::decryptFolder)
                }
            }
        }
    }

    fun hasDriveFolders(): Boolean =
        database.librarySourceQueries
            .all()
            .executeAsList()
            .any { it.kind in DRIVE_KINDS }

    fun cryptRemote(): String? =
        secrets
            .load()
            ?.lineSequence()
            ?.firstOrNull()
            ?.removeSurrounding("[", "]")

    /**
     * Lists the folder once, so a wrong folder or crypt config fails here rather than in the
     * background. A folder nested with a library folder is refused: its files would be listed twice.
     */
    fun addDrive(folderId: String, name: String, encryption: Encryption): AddFolderResult {
        val kind = if (encryption == Encryption.RcloneCrypt) KIND_CRYPT else KIND_DRIVE
        sourceAt(kind, folderId).check()?.let { return AddFolderResult.FolderUnreadable(it) }
        val drives =
            database.librarySourceQueries
                .all()
                .executeAsList()
                .filter { it.kind in DRIVE_KINDS }
        when (val nesting = Nesting.of(folderId, drives.map { it.root }) { DriveSource(it, tokens, driveApi) }) {
            is Nesting.Inside -> return AddFolderResult.Overlaps(
                drives.first { it.root == nesting.root }.id,
                inside = true,
            )

            is Nesting.Holds -> return AddFolderResult.Overlaps(
                drives.first { it.root == nesting.root }.id,
                inside = false,
            )

            is Nesting.Unknown -> return AddFolderResult.FolderUnreadable(nesting.error)

            Nesting.Apart -> Unit
        }
        return add(kind, folderId, name)
    }

    /**
     * Points library folder [sourceId] at Drive folder [folderId], read as [encryption]
     * says: for a folder whose place changed. Its photos stay: the next walk matches each file listed there to the
     * old one of the same kind, size and modified time, keeping its choices and processing.
     * Refused like [addDrive] when the new place can't be read or overlaps another folder.
     */
    fun reconnect(sourceId: Long, folderId: String, encryption: Encryption): AddFolderResult {
        val kind = if (encryption == Encryption.RcloneCrypt) KIND_CRYPT else KIND_DRIVE
        sourceAt(kind, folderId).check()?.let { return AddFolderResult.FolderUnreadable(it) }
        val others =
            database.librarySourceQueries
                .all()
                .executeAsList()
                .filter { it.id != sourceId }
        others.firstOrNull { it.kind == kind && it.root == folderId }?.let {
            return AddFolderResult.AlreadyAdded(
                it.id,
            )
        }
        val drives = others.filter { it.kind in DRIVE_KINDS }
        when (val nesting = Nesting.of(folderId, drives.map { it.root }) { DriveSource(it, tokens, driveApi) }) {
            is Nesting.Inside -> return AddFolderResult.Overlaps(
                drives.first { it.root == nesting.root }.id,
                inside = true,
            )

            is Nesting.Holds -> return AddFolderResult.Overlaps(
                drives.first { it.root == nesting.root }.id,
                inside = false,
            )

            is Nesting.Unknown -> return AddFolderResult.FolderUnreadable(nesting.error)

            Nesting.Apart -> Unit
        }
        database.librarySourceQueries.reconnect(kind, folderId, sourceId)
        return AddFolderResult.Added(sourceId)
    }

    /**
     * Names library folder [sourceId] [name] on this phone; the folder in Drive keeps its
     * own name. False when no such folder is in the library.
     *
     * @param name trimmed and not empty; the host checks it.
     */
    fun rename(sourceId: Long, name: String): Boolean = database.librarySourceQueries.rename(name, sourceId).value > 0

    fun exists(sourceId: Long): Boolean = database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() != null

    /**
     * The folders directly inside folder [path] of library folder [sourceId] ("" for the
     * library folder itself), by name. A folder is known from the files a walk found in it
     * or below it, and from being hidden on this phone (Scanner.skipFolder), so a hidden
     * folder left with no files can still be shown again. Empty for a folder with none,
     * or no such library folder.
     */
    fun subfolders(sourceId: Long, path: String): List<Subfolder> {
        val prefix = if (path.isEmpty()) "" else "$path/"
        val hidden =
            database.librarySourceQueries
                .skippedPaths(sourceId)
                .executeAsList()
                .toSet()
        // Paths below [path] with their own photos and videos; a hidden one may hold none.
        val below =
            database.librarySourceQueries.filesBelow(sourceId, path).executeAsList().map {
                // Every group has a row, so its sums are never null; SQLDelight types them nullable.
                Triple(it.parent_path.removePrefix(prefix), it.photos ?: 0, it.videos ?: 0)
            } + hidden.filter { it.startsWith(prefix) && it != path }.map { Triple(it.removePrefix(prefix), 0L, 0L) }
        val counts = sortedMapOf<String, LongArray>()
        val inside = HashMap<String, MutableSet<String>>()
        for ((rest, photos, videos) in below) {
            val name = rest.substringBefore('/')
            val own = counts.getOrPut(name) { longArrayOf(0, 0) }
            if (rest == name) {
                own[0] += photos
                own[1] += videos
            } else {
                inside.getOrPut(name) { HashSet() } += rest.substringAfter('/').substringBefore('/')
            }
        }
        return counts.map { (name, own) ->
            val at = prefix + name
            Subfolder(
                name = name,
                path = at,
                photos = own[0],
                videos = own[1],
                folders = inside[name]?.size ?: 0,
                hidden = at in hidden,
                hiddenBelow = hidden.any { it.startsWith("$at/") },
            )
        }
    }

    /** Adds a folder of [kind] at [root]; tests add their own kinds this way. */
    internal fun add(kind: String, root: String, name: String): AddFolderResult =
        database.transactionWithResult {
            database.librarySourceQueries.byRoot(kind, root).executeAsOneOrNull()?.let {
                return@transactionWithResult AddFolderResult.AlreadyAdded(it)
            }
            database.librarySourceQueries.insert(kind, root, name)
            AddFolderResult.Added(database.librarySourceQueries.lastInsertedId().executeAsOne())
        }

    /**
     * Removes a folder and its catalog entries; the crypt config goes with the last crypt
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
                folder.kind == KIND_CRYPT &&
                    database.librarySourceQueries
                        .all()
                        .executeAsList()
                        .none { it.kind == KIND_CRYPT }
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
                    DriveSource(root, tokens, driveApi)
                }

                KIND_CRYPT -> {
                    cryptKeys()?.let { (config, keys) ->
                        CryptSource(DriveSource(root, tokens, driveApi), config, keys)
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
        const val KIND_CRYPT = "drive-crypt"
        private val DRIVE_KINDS = setOf(KIND_DRIVE, KIND_CRYPT)
    }
}

sealed interface AddFolderResult {
    data class Added(val sourceId: Long) : AddFolderResult

    data class AlreadyAdded(val sourceId: Long) : AddFolderResult

    data class Overlaps(val sourceId: Long, val inside: Boolean) : AddFolderResult

    data class FolderUnreadable(val error: SourceError) : AddFolderResult
}

/**
 * A folder inside a library folder, at [path] below its root (as walks name it).
 *
 * @property photos the present photos directly in it, counted as the timeline counts them.
 * @property videos the present videos directly in it, Live Photos' videos left out.
 * @property folders how many folders directly inside it are known ([Folders.subfolders] lists them).
 * @property hidden hidden on this phone: the files directly in it are out of the library and read no further.
 * @property hiddenBelow whether a folder anywhere inside it is hidden.
 */
data class Subfolder(
    val name: String,
    val path: String,
    val photos: Long,
    val videos: Long,
    val folders: Int,
    val hidden: Boolean,
    val hiddenBelow: Boolean,
)

sealed interface RemoveFolderResult {
    data object Removed : RemoveFolderResult

    data object NotFound : RemoveFolderResult
}

enum class Encryption {
    None,

    RcloneCrypt,
}
