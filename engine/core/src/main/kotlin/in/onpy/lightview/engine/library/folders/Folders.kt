// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.folders
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.data.choices.DisplayName
import `in`.onpy.lightview.engine.data.choices.KIND_PHONE
import `in`.onpy.lightview.engine.data.choices.LibraryFolder
import `in`.onpy.lightview.engine.data.choices.UserData
import `in`.onpy.lightview.engine.data.choices.folderKey
import `in`.onpy.lightview.engine.library.connections.AccessAlert
import `in`.onpy.lightview.engine.library.scan.Scanner
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.source.crypt.ConfigCheck
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptKeys
import `in`.onpy.lightview.engine.source.crypt.CryptProblem
import `in`.onpy.lightview.engine.source.crypt.CryptSource
import `in`.onpy.lightview.engine.source.crypt.NameCipher
import `in`.onpy.lightview.engine.source.drive.Browse
import `in`.onpy.lightview.engine.source.drive.DRIVE_API
import `in`.onpy.lightview.engine.source.drive.DriveFolders
import `in`.onpy.lightview.engine.source.drive.DriveLocation
import `in`.onpy.lightview.engine.source.drive.DriveSource
import `in`.onpy.lightview.engine.source.drive.Nesting
import `in`.onpy.lightview.engine.source.drive.TokenProvider
import java.time.Instant

/**
 * The folder list is synced with the user's choices; which folders this phone shows, and what it
 * hides inside them, are its own. The catalog holds only the folders shown here.
 */
class Folders(
    private val database: CatalogDatabase,
    private val userData: UserData,
    private val changed: () -> Unit,
    private val secrets: SecretStore,
    private val tokens: TokenProvider,
    private val sources: (kind: String, root: String) -> MediaSource? = { _, _ -> null },
    private val driveApi: String = DRIVE_API,
) {
    /** The alert the folders' Drive access calls for: from the run log's complete walks and the scans that lost it. */
    fun accessAlert(signedIn: Boolean, now: Instant): AccessAlert? =
        AccessAlert.of(
            signedIn = signedIn,
            walks =
                database.runLogQueries
                    .lastCompleteWalks()
                    .executeAsList()
                    .map { it.display_name to it.finished_at?.let(Instant::ofEpochMilli) },
            lost = database.scanRunQueries.accessLost().executeAsList(),
            now = now,
        )

    /** Keys for the kept config, derived once: scrypt is deliberately slow. */
    private var crypt: Pair<CryptConfig, CryptKeys>? = null

    /**
     * Kept only when it opens the library's encrypted folders: a config with other passwords
     * would make every file read as unreadable. Blocks on the network.
     */
    @Synchronized
    fun importCrypt(text: String): CryptConfig.Parsed {
        val parsed = CryptConfig.parse(text)
        if (parsed !is CryptConfig.Parsed.Valid) return parsed
        val keys = CryptKeys.derive(parsed.config)
        refusal(parsed.config, keys)?.let { return CryptConfig.Parsed.Invalid(it) }
        secrets.save(parsed.section)
        crypt = parsed.config to keys
        recordCryptChecks()
        return parsed
    }

    /** With no encrypted folder shown here, [config] must fit one of the library's checks, if any. */
    private fun refusal(config: CryptConfig, keys: CryptKeys): CryptProblem? {
        val encrypted = userData.libraryFolders().filter { it.kind == KIND_CRYPT }
        val fits = { folder: LibraryFolder ->
            folder.cryptCheck?.let { ConfigCheck.fits(config, keys, folder.root, it) }
        }
        for (folder in encrypted.filter { it.shown }) {
            val check =
                fits(folder) ?: ConfigCheck.of(config, DriveSource(folder.root, tokens, driveApi), keys).let {
                    if (it is ConfigCheck.CantCheck) {
                        return CryptProblem.CantCheck(folder.name, it.error)
                    }
                    it == ConfigCheck.Opens
                }
            if (!check) {
                return CryptProblem.DoesNotOpen(folder.name)
            }
        }
        if (encrypted.none { it.shown } && encrypted.any { it.cryptCheck != null } &&
            encrypted.none { fits(it) == true }
        ) {
            return CryptProblem.DoesNotOpenLibrary
        }
        return null
    }

    /** Folders added before crypt checks were kept have none, and other devices need one. */
    fun recordCryptChecks() {
        val missing = userData.libraryFolders().filter { it.kind == KIND_CRYPT && it.shown && it.cryptCheck == null }
        if (missing.isEmpty()) return
        val (config, keys) = cryptKeys() ?: return
        missing.forEach { userData.setCryptCheck(it.key, ConfigCheck.value(config, keys, it.root)) }
        changed()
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

    /** Lists nothing until Android grants access to photos; a walk then finds them. */
    fun addPhone(): AddFolderResult = add(KIND_PHONE, root = "", name = KIND_PHONE)

    fun hasPhone(): Boolean =
        database.librarySourceQueries
            .all()
            .executeAsList()
            .any { it.on_phone != 0L }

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
        return add(kind, folderId, name, cryptCheckOf(kind, folderId))
    }

    private fun cryptCheckOf(kind: String, folderId: String): String? =
        if (kind ==
            KIND_CRYPT
        ) {
            cryptKeys()?.let { (config, keys) -> ConfigCheck.value(config, keys, folderId) }
        } else {
            null
        }

    /**
     * The next walk matches each file to the old one at the same path and size, or failing that
     * the same kind, size and modified time, so its choices and processing stay.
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
        val row =
            database.librarySourceQueries.byId(sourceId).executeAsOneOrNull()
                ?: return AddFolderResult.FolderUnreadable(SourceError.NotFound)
        userData.reconnectFolder(folderKey(row.kind, row.root), kind, folderId, cryptCheckOf(kind, folderId))
        changed()
        return AddFolderResult.Added(sourceId)
    }

    fun rename(sourceId: Long, name: DisplayName): Boolean {
        val key = keyOf(sourceId) ?: return false
        return userData.renameFolder(key, name).also { if (it) changed() }
    }

    private fun keyOf(sourceId: Long): String? =
        database.librarySourceQueries
            .byId(sourceId)
            .executeAsOneOrNull()
            ?.let { folderKey(it.kind, it.root) }

    fun exists(sourceId: Long): Boolean = database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() != null

    /**
     * Hidden folders are listed even with no files, so they can be shown again. The phone's folders are one flat
     * list of those holding photos, as its own gallery shows them, rather than the tree of its storage.
     */
    fun subfolders(sourceId: Long, path: String): List<Subfolder> {
        val queries = database.librarySourceQueries
        if (queries.byId(sourceId).executeAsOneOrNull()?.on_phone == 1L) {
            return if (path.isEmpty()) phoneFolders(sourceId) else emptyList()
        }
        val prefix = if (path.isEmpty()) "" else "$path/"
        val everywhere = queries.excludedPaths(sourceId).executeAsList().toSet()
        val hidden = queries.skippedPaths(sourceId).executeAsList().toSet() + everywhere
        val below =
            queries.filesBelow(sourceId, path).executeAsList().map {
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
                everywhere = at in everywhere,
                byId = queries.dirAt(sourceId, at).executeAsOneOrNull() != null,
                hiddenBelow = hidden.any { it.startsWith("$at/") },
            )
        }
    }

    /** Whether [path] is one of the folders [subfolders] lists, as the phone's flat list or Drive's tree has it. */
    fun lists(sourceId: Long, path: String): Boolean {
        val phone =
            database.librarySourceQueries
                .byId(sourceId)
                .executeAsOneOrNull()
                ?.on_phone == 1L
        return subfolders(sourceId, if (phone) "" else path.substringBeforeLast('/', "")).any { it.path == path }
    }

    /** Named by their last part, or in full where two share it ("DCIM/Camera" beside "Pictures/Camera"). */
    private fun phoneFolders(sourceId: Long): List<Subfolder> {
        val queries = database.librarySourceQueries
        val hidden = queries.skippedPaths(sourceId).executeAsList().toSet()
        val rows = queries.filesBelow(sourceId, "").executeAsList().associateBy { it.parent_path }
        val covers = queries.folderCovers(sourceId).executeAsList().associate { it.parent_path to it.id }
        val paths = rows.keys + hidden
        val names = paths.groupingBy { it.substringAfterLast('/') }.eachCount()
        return paths
            .map { at ->
                val name = at.substringAfterLast('/')
                Subfolder(
                    name = if (names.getValue(name) > 1) at else name,
                    path = at,
                    photos = rows[at]?.photos ?: 0,
                    videos = rows[at]?.videos ?: 0,
                    folders = 0,
                    hidden = at in hidden,
                    everywhere = false,
                    byId = false,
                    hiddenBelow = false,
                    coverId = covers[at],
                )
            }.sortedBy { it.name.lowercase() }
    }

    /** Hiding [everywhere] needs the folder's ID ([Subfolder.byId]); false without one. */
    fun showSubfolder(sourceId: Long, path: String, shown: Boolean, everywhere: Boolean): Boolean {
        val key = keyOf(sourceId) ?: return false
        val dir = database.librarySourceQueries.dirAt(sourceId, path).executeAsOneOrNull()
        when {
            shown -> {
                userData.skipHere(key, path, skipped = false)
                if (dir != null && path in database.librarySourceQueries.excludedPaths(sourceId).executeAsList()) {
                    userData.excludeEverywhere(key, dir, excluded = false)
                    changed()
                }
                Scanner(database).folderShown(sourceId)
            }

            everywhere -> {
                userData.excludeEverywhere(key, dir ?: return false, excluded = true)
                changed()
            }

            else -> {
                userData.skipHere(key, path, skipped = true)
            }
        }
        return true
    }

    fun add(kind: String, root: String, name: String, cryptCheck: String? = null): AddFolderResult {
        database.librarySourceQueries.byRoot(kind, root).executeAsOneOrNull()?.let {
            return AddFolderResult.AlreadyAdded(it)
        }
        userData.addFolder(kind, root, name, cryptCheck)
        changed()
        return database.librarySourceQueries
            .byRoot(kind, root)
            .executeAsOneOrNull()
            ?.let(AddFolderResult::Added) ?: AddFolderResult.FolderUnreadable(SourceError.Unknown)
    }

    fun notShown(): List<LibraryFolder> = userData.libraryFolders().filter { !it.shown }

    fun show(key: String): ShowFolderResult {
        val folder = userData.libraryFolders().firstOrNull { it.key == key } ?: return ShowFolderResult.NotFound
        if (folder.kind == KIND_CRYPT) {
            val (config, keys) = cryptKeys() ?: return ShowFolderResult.NeedsConfig
            val check = folder.cryptCheck
            if (check != null &&
                !ConfigCheck.fits(config, keys, folder.root, check)
            ) {
                return ShowFolderResult.ConfigDoesNotFit
            }
        }
        userData.showFolder(key)
        return database.librarySourceQueries
            .byRoot(folder.kind, folder.root)
            .executeAsOneOrNull()
            ?.let(ShowFolderResult::Shown) ?: ShowFolderResult.NotFound
    }

    /** Choices and backed-up data stay, keyed by content. A running pass skips removed folders. */
    @Synchronized
    fun remove(sourceId: Long, fromLibrary: Boolean): RemoveFolderResult {
        val folder =
            database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() ?: return RemoveFolderResult.NotFound
        val key = folderKey(folder.kind, folder.root)
        if (!userData.removeFolder(key, fromLibrary)) return RemoveFolderResult.NotFound
        if (fromLibrary) changed()
        val lastCrypt =
            folder.kind == KIND_CRYPT &&
                database.librarySourceQueries
                    .all()
                    .executeAsList()
                    .none { it.kind == KIND_CRYPT }
        if (lastCrypt) {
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

/** @property videos Live Photos' videos left out. */
data class Subfolder(
    val name: String,
    val path: String,
    val photos: Long,
    val videos: Long,
    val folders: Int,
    val hidden: Boolean,
    val everywhere: Boolean,
    val byId: Boolean,
    val hiddenBelow: Boolean,
    /** The phone's folders only: the item its tile shows. */
    val coverId: String? = null,
)

sealed interface ShowFolderResult {
    data class Shown(val sourceId: Long) : ShowFolderResult

    data object NotFound : ShowFolderResult

    data object NeedsConfig : ShowFolderResult

    data object ConfigDoesNotFit : ShowFolderResult
}

sealed interface RemoveFolderResult {
    data object Removed : RemoveFolderResult

    data object NotFound : RemoveFolderResult
}

enum class Encryption {
    None,

    RcloneCrypt,
}
