// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.folders
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.catalog.db.FolderCovers
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.data.choices.FolderFold
import `in`.onpy.lightview.engine.data.choices.FolderRows
import `in`.onpy.lightview.engine.data.choices.LibraryFolder
import `in`.onpy.lightview.engine.data.choices.PHONE_KEY
import `in`.onpy.lightview.engine.data.choices.folder
import `in`.onpy.lightview.engine.data.choices.folderKey
import `in`.onpy.lightview.engine.data.db.onPhone
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.kept.PreviewFiles
import `in`.onpy.lightview.engine.library.connections.CryptConfigs
import `in`.onpy.lightview.engine.library.connections.CryptRemote
import `in`.onpy.lightview.engine.library.connections.Sources
import `in`.onpy.lightview.engine.library.scan.Sweep
import `in`.onpy.lightview.engine.source.Encryption
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.source.crypt.ConfigCheck
import `in`.onpy.lightview.engine.source.drive.DrivePlace
import `in`.onpy.lightview.engine.source.drive.Nesting
import `in`.onpy.lightview.engine.catalog.db.Folder as FolderRow

/**
 * The folder list is synced with the user's choices; which folders this phone shows, and what it
 * hides inside them, are its own. The catalog holds only the folders shown here. Blocks: call off the
 * main thread. Adding, reconnecting or showing a folder, or removing the phone's, asks its reader to look.
 */
class Folders internal constructor(
    private val database: CatalogDatabase,
    private val choices: FolderChoices,
    val subfolders: Subfolders,
    val sources: Sources,
    val crypt: CryptConfigs,
    private val changed: () -> Unit,
    // The phone's own index for the phone's folder, a walk for any other.
    private val askReader: suspend (FolderKind?) -> Unit,
) {
    private val driveCheck = DriveCheck(choices, sources, crypt)

    val encrypted = EncryptedFolders(database, choices, sources, crypt, changed)

    /**
     * Lists nothing until Android grants access to photos; the phone's index then finds them. It is asked to look
     * whatever the result, so adding them again after access changed looks again.
     */
    suspend fun addPhone(): AddFolderResult =
        add(FolderKind.Phone.dbValue, root = "", name = FolderKind.Phone.dbValue).also {
            if (it !is AddFolderResult.Added) askReader(FolderKind.Phone)
        }

    /**
     * Lists the folder once, so a wrong folder or crypt config fails here rather than in the
     * background. A folder inside another of the library's, or holding one, is refused: its files would be
     * listed twice. [cryptKey] null adds it plain.
     */
    suspend fun addDrive(account: String, folderId: String, name: String, cryptKey: String?): AddFolderResult =
        sources.withOwnId(account, folderId) { id ->
            val kind = FolderKind.drive(if (cryptKey == null) Encryption.None else Encryption.RcloneCrypt)
            val access = FolderAccess(account, cryptKey, cryptKey?.let { crypt.checkOf(it, id) })
            val others = database.librarySourceQueries.all().executeAsList()
            driveCheck.refusal(kind, id, access, others) ?: add(kind.dbValue, id, name, access)
        }

    /**
     * The next walk matches each file to the old one at the same path and size, or failing that
     * the same kind, size and modified time, so its choices and processing stay.
     */
    suspend fun reconnect(sourceId: Long, account: String, folderId: String, cryptKey: String?): AddFolderResult =
        sources.withOwnId(account, folderId) { id ->
            val kind = FolderKind.drive(if (cryptKey == null) Encryption.None else Encryption.RcloneCrypt)
            val rows = database.librarySourceQueries.all().executeAsList()
            val row =
                rows.firstOrNull { it.id == sourceId }
                    ?: return AddFolderResult.FolderUnreadable(SourceError.NotFound)
            val access = FolderAccess(account, cryptKey, cryptKey?.let { crypt.checkOf(it, id) })
            driveCheck.refusal(kind, id, access, rows - row)?.let { return it }
            choices.reconnectFolder(folderKey(row.kind, row.root), kind.dbValue, id, access)
            // The same folder read another way moves no row.
            database.scanRunQueries.startOver(sourceId)
            changed()
            askReader(kind)
            AddFolderResult.Added(sourceId)
        }

    fun rename(sourceId: Long, name: DisplayName): Boolean {
        val key = database.folderKeyOf(sourceId) ?: return false
        return choices.renameFolder(key, name).also { if (it) changed() }
    }

    suspend fun add(
        kind: String,
        root: String,
        name: String,
        access: FolderAccess = FolderAccess.NONE,
    ): AddFolderResult {
        database.librarySourceQueries.byRoot(kind, root).executeAsOneOrNull()?.let {
            return AddFolderResult.AlreadyAdded(it)
        }
        choices.addFolder(kind, root, name, access)
        changed()
        val added =
            database.librarySourceQueries.byRoot(kind, root).executeAsOneOrNull()
                ?: return AddFolderResult.FolderUnreadable(SourceError.Unknown)
        askReader(FolderKind.of(kind))
        return AddFolderResult.Added(added)
    }

    /** The Google account a folder shown here reads through; null for the phone's. */
    fun accountOf(sourceId: Long): String? = database.folderKeyOf(sourceId)?.let(choices::folder)?.account

    fun notShown(): List<LibraryFolder> = choices.folded().byName.filter { !it.shown }

    suspend fun show(key: String): ShowFolderResult {
        val folder = choices.folded().byName.firstOrNull { it.key == key } ?: return ShowFolderResult.NotFound
        if (FolderKind.of(folder.kind) == FolderKind.DriveCrypt) {
            crypt.keyFor(folder)
                ?: return if (crypt.isEmpty()) ShowFolderResult.NeedsConfig else ShowFolderResult.ConfigDoesNotFit
        }
        choices.showFolder(key)
        val shown =
            database.librarySourceQueries.byRoot(folder.kind, folder.root).executeAsOneOrNull()
                ?: return ShowFolderResult.NotFound
        askReader(FolderKind.of(folder.kind))
        return ShowFolderResult.Shown(shown)
    }

    suspend fun remove(sourceId: Long, fromLibrary: Boolean): RemoveFolderResult =
        database.folderKeyOf(sourceId)?.let { remove(it, fromLibrary) } ?: RemoveFolderResult.NotFound

    /**
     * By its library key, so a folder not shown here can go too. Choices and backed-up data stay, keyed by
     * content. A running pass skips removed folders.
     */
    suspend fun remove(key: String, fromLibrary: Boolean): RemoveFolderResult {
        if (!choices.removeFolder(key, fromLibrary)) return RemoveFolderResult.NotFound
        if (fromLibrary) changed()
        when (FolderKind.of(key.substringBefore(':'))) {
            FolderKind.Phone -> askReader(FolderKind.Phone)
            FolderKind.Drive, FolderKind.DriveCrypt -> crypt.forgetUnused()
            null -> Unit
        }
        return RemoveFolderResult.Removed
    }
}

private inline fun Sources.withOwnId(
    account: String,
    folderId: String,
    then: (id: String) -> AddFolderResult,
): AddFolderResult {
    val id =
        try {
            ownId(account, folderId)
        } catch (e: SourceException) {
            return AddFolderResult.FolderUnreadable(e.error)
        }
    return then(id)
}

/** Whether a Drive folder can join the library: listed once, and apart from its other folders. */
private class DriveCheck(
    private val choices: FolderChoices,
    private val sources: Sources,
    private val crypt: CryptConfigs,
) {
    /** Null when it can. Blocks on the network. */
    fun refusal(kind: FolderKind, folderId: String, access: FolderAccess, others: List<FolderRow>): AddFolderResult? {
        // A library folder has one key, whichever account or config reads it: a shared one shows in several.
        others.firstOrNull { FolderKind.of(it.kind)?.signsIn == true && isAt(it, folderId) }?.let {
            return AddFolderResult.AlreadyAdded(it.id)
        }
        // Taken over with another account or config, it would stop on the devices that read it with theirs.
        val listed = choices.folder(folderKey(kind.dbValue, folderId))
        if (listed != null && (listed.kind != kind.dbValue || (listed.account ?: access.account) != access.account)) {
            return AddFolderResult.InLibrary
        }
        if (access.crypt != null && crypt.keys(access.crypt) == null) {
            return AddFolderResult.FolderUnreadable(SourceError.KeyMismatch)
        }
        sources.at(kind.dbValue, folderId, access).check()?.let { return AddFolderResult.FolderUnreadable(it) }
        val byAccount =
            others
                .filter { FolderKind.of(it.kind)?.signsIn == true }
                .groupBy { choices.folder(folderKey(it.kind, it.root))?.account }
        overlap(folderId, access.account, byAccount[access.account].orEmpty())?.let { return it }
        // Another account's folder may hold this one, shared; what it can't tell doesn't count.
        return byAccount
            .filterKeys { it != access.account }
            .firstNotNullOfOrNull { (account, rows) -> overlap(folderId, account, rows) as? AddFolderResult.Overlaps }
    }

    // A folder added before 0.9.5 may be My Drive by its alias.
    private fun isAt(row: FolderRow, folderId: String): Boolean {
        if (row.root != DrivePlace.MyDrive.id) return row.root == folderId
        return try {
            sources.ownId(choices.folder(folderKey(row.kind, row.root))?.account, row.root) == folderId
        } catch (_: SourceException) {
            false
        }
    }

    private fun overlap(folderId: String, account: String?, rows: List<FolderRow>): AddFolderResult? {
        val drive = { root: String -> sources.drive(root, account) }
        return when (val nesting = Nesting.of(folderId, rows.map { it.root }, drive)) {
            is Nesting.Inside -> AddFolderResult.Overlaps(rows.first { it.root == nesting.root }.id, inside = true)
            is Nesting.Holds -> AddFolderResult.Overlaps(rows.first { it.root == nesting.root }.id, inside = false)
            is Nesting.Unknown -> AddFolderResult.FolderUnreadable(nesting.error)
            Nesting.Apart -> null
        }
    }
}

/** Which crypt config opens each encrypted folder on this device. */
class EncryptedFolders internal constructor(
    private val database: CatalogDatabase,
    private val choices: FolderChoices,
    private val sources: Sources,
    private val crypt: CryptConfigs,
    private val changed: () -> Unit,
) {
    /** Null when this device has no config for it, or it isn't encrypted. */
    fun configOf(sourceId: Long): CryptRemote? =
        database
            .folderKeyOf(sourceId)
            ?.let(choices::folder)
            ?.takeIf { FolderKind.of(it.kind) == FolderKind.DriveCrypt }
            ?.let(crypt::keyFor)
            ?.let(crypt::remote)

    /**
     * Opens the folder with another imported config, kept only once it reads the folder's files: the same keys
     * read again with no downloads. Blocks on the network.
     */
    fun replace(sourceId: Long, cryptKey: String): ReplaceConfigResult {
        val key = database.folderKeyOf(sourceId) ?: return ReplaceConfigResult.NotFound
        val folder = choices.folder(key) ?: return ReplaceConfigResult.NotFound
        if (FolderKind.of(folder.kind) != FolderKind.DriveCrypt) return ReplaceConfigResult.NotFound
        val (config, keys) = crypt.keys(cryptKey) ?: return ReplaceConfigResult.NotFound
        // A check that doesn't fit may be the wrong config's own: plain names decode with any. The files tell.
        if (folder.cryptCheck?.let { ConfigCheck.fits(config, keys, folder.root, it) } != true) {
            when (val check = ConfigCheck.of(config, sources.drive(folder.root, folder.account), keys)) {
                ConfigCheck.Opens -> Unit
                ConfigCheck.DoesNotOpen -> return ReplaceConfigResult.DoesNotOpen
                is ConfigCheck.CantCheck -> return ReplaceConfigResult.CantCheck(check.error)
            }
        }
        choices.setAccess(key, FolderAccess(null, cryptKey, ConfigCheck.value(config, keys, folder.root)))
        crypt.forgetUnused()
        changed()
        return ReplaceConfigResult.Replaced
    }
}

sealed interface ReplaceConfigResult {
    data object Replaced : ReplaceConfigResult

    data object NotFound : ReplaceConfigResult

    data object DoesNotOpen : ReplaceConfigResult

    data class CantCheck(val error: SourceError) : ReplaceConfigResult
}

/** What this phone shows inside each folder, as the folder screen lists it. */
class Subfolders internal constructor(
    private val database: CatalogDatabase,
    private val choices: FolderChoices,
    private val sweep: Sweep,
    private val files: PreviewFiles,
    private val changed: () -> Unit,
) {
    fun exists(sourceId: Long): Boolean = database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() != null

    /**
     * Hidden folders are listed even with no files, so they can be shown again. The phone's folders are one flat
     * list of those holding photos, as its own gallery shows them, rather than the tree of its storage.
     */
    fun subfolders(sourceId: Long, path: String): List<Subfolder> {
        val queries = database.librarySourceQueries
        if (queries.onPhone(sourceId)) {
            return if (path.isEmpty()) phoneFolders(sourceId) else emptyList()
        }
        val prefix = if (path.isEmpty()) "" else "$path/"
        val everywhere = queries.excludedPaths(sourceId).executeAsList().toSet()
        val hidden = queries.skippedPaths(sourceId).executeAsList().toSet() + everywhere
        val below =
            if (path.isEmpty()) {
                queries.foldersOf(sourceId).executeAsList()
            } else {
                queries.foldersUnder(sourceId, prefix, "${path}0").executeAsList()
            }
        val covers =
            queries
                .folderCovers(
                    sourceId,
                    prefix,
                    if (path.isEmpty()) LAST_PATH else "${path}0",
                ).executeAsList()
                .groupBy {
                    it.parent_path.removePrefix(prefix).substringBefore('/')
                }
        return (below + hidden.filter { it.startsWith(prefix) && it != path })
            .mapTo(sortedSetOf()) { it.removePrefix(prefix).substringBefore('/') }
            .map { name ->
                val at = prefix + name
                Subfolder(
                    name = name,
                    path = at,
                    hidden = at in hidden,
                    everywhere = at in everywhere,
                    byId = queries.dirAt(sourceId, at).executeAsOneOrNull() != null,
                    cover = covers[name].orEmpty().newest(),
                )
            }
    }

    private fun List<FolderCovers>.newest(): FolderCover? = maxByOrNull { it.newest }?.let(::coverOf)

    private fun coverOf(row: FolderCovers) =
        FolderCover(
            row.id,
            row.content_key?.let { key -> files.thumbnail(key, row.thumb_tier!!, row.thumb_version!!).path },
        )

    /** [hide] hides the files the last walk didn't find. */
    fun resolveHeld(sourceId: Long, hide: Boolean): Long = sweep.resolveHeld(sourceId, hide)

    /** Whether [path] is one of the folders [subfolders] lists, using indexed existence queries. */
    fun lists(sourceId: Long, path: String): Boolean {
        if (path.isEmpty()) return false
        val queries = database.librarySourceQueries
        return if (queries.onPhone(sourceId)) {
            queries.hasPhoneFolder(sourceId, path).executeAsOne()
        } else {
            queries.hasDriveFolder(sourceId, path, "$path/", "${path}0").executeAsOne()
        }
    }

    /** Named by their last part, or in full where two share it ("DCIM/Camera" beside "Pictures/Camera"). */
    private fun phoneFolders(sourceId: Long): List<Subfolder> {
        val queries = database.librarySourceQueries
        val hidden = queries.skippedPaths(sourceId).executeAsList().toSet()
        val covers =
            queries.folderCovers(sourceId, "", LAST_PATH).executeAsList().associate {
                it.parent_path to
                    coverOf(it)
            }
        val paths = queries.foldersOf(sourceId).executeAsList().toSet() + hidden
        val names = paths.groupingBy { it.substringAfterLast('/') }.eachCount()
        return paths
            .map { at ->
                val name = at.substringAfterLast('/')
                Subfolder(
                    name = if (names.getValue(name) > 1) at else name,
                    path = at,
                    hidden = at in hidden,
                    everywhere = false,
                    byId = false,
                    cover = covers[at],
                )
            }.sortedBy { it.name.lowercase() }
    }

    /** Hiding [everywhere] needs the folder's ID ([Subfolder.byId]); false without one. */
    fun show(sourceId: Long, path: String, shown: Boolean, everywhere: Boolean): Boolean {
        val key = database.folderKeyOf(sourceId) ?: return false
        val dir = database.librarySourceQueries.dirAt(sourceId, path).executeAsOneOrNull()
        when {
            shown -> {
                choices.skipHere(key, path, skipped = false)
                if (dir != null && path in database.librarySourceQueries.excludedPaths(sourceId).executeAsList()) {
                    choices.excludeEverywhere(key, dir, excluded = false)
                    changed()
                }
                sweep.release(sourceId)
            }

            everywhere -> {
                choices.excludeEverywhere(key, dir ?: return false, excluded = true)
                changed()
            }

            else -> {
                choices.skipHere(key, path, skipped = true)
            }
        }
        return true
    }
}

/** After every path, as SQLite compares them: the last character there is. */
private const val LAST_PATH = "\uDBFF\uDFFF"

internal fun CatalogDatabase.folderKeyOf(sourceId: Long): String? =
    librarySourceQueries
        .byId(sourceId)
        .executeAsOneOrNull()
        ?.let { folderKey(it.kind, it.root) }

internal class LibrarySourceRows(private val catalog: CatalogDatabase) : FolderRows {
    /**
     * "Not shown" only comes from an operation or the user's choice here, never from something missing, so a
     * folder the log never named stays. One that moved to a place shown here keeps its files.
     */
    override fun follow(fold: FolderFold) {
        val folders = catalog.librarySourceQueries
        val rows = folders.all().executeAsList().associateByTo(mutableMapOf()) { folderKey(it.kind, it.root) }
        for ((key, row) in rows.toMap()) {
            if (key in fold.shown || (key !in fold.library && key !in fold.removed)) continue
            val to = fold.placeOf(key)?.takeIf { key in fold.removed && it in fold.shown && it !in rows }
            if (to != null) {
                val kind = fold.library.getValue(to).kind
                folders.reconnect(kind, to.substringAfter(':'), row.id)
                catalog.scanRunQueries.startOver(row.id)
                rows.remove(key)
                rows[to] = row.copy(kind = kind, root = to.substringAfter(':'))
            } else {
                folders.deleteAssetsOf(row.id)
                folders.delete(row.id)
            }
        }
        for (key in fold.shown) {
            val folder = fold.library.getValue(key)
            val row = rows[key]
            val id =
                if (row == null) {
                    folders.insert(folder.kind, key.substringAfter(':'), folder.name, if (key == PHONE_KEY) 1 else 0)
                    folders.lastInsertedId().executeAsOne()
                } else {
                    if (row.kind != folder.kind || row.display_name != folder.name) {
                        folders.update(folder.kind, folder.name, row.id)
                    }
                    row.id
                }
            val wantSkipped = fold.skippedIn(key)
            val haveSkipped = folders.skippedPaths(id).executeAsList().toSet()
            (haveSkipped - wantSkipped).forEach { folders.unskip(id, it) }
            (wantSkipped - haveSkipped).forEach { folders.skip(id, it) }
            val wantExcluded = fold.excluded[key].orEmpty()
            val haveExcluded = folders.excludedDirIds(id).executeAsList().toSet()
            (haveExcluded - wantExcluded).forEach { folders.unexclude(id, it) }
            (wantExcluded - haveExcluded).forEach { folders.exclude(id, it) }
        }
    }
}

sealed interface AddFolderResult {
    data class Added(val sourceId: Long) : AddFolderResult

    data class AlreadyAdded(val sourceId: Long) : AddFolderResult

    data class Overlaps(val sourceId: Long, val inside: Boolean) : AddFolderResult

    /** In the library through another account or config, and not shown here. */
    data object InLibrary : AddFolderResult

    data class FolderUnreadable(val error: SourceError) : AddFolderResult
}

/** @property cover of the newest photo in it or the folders inside, hidden or not. */
data class Subfolder(
    val name: String,
    val path: String,
    val hidden: Boolean,
    val everywhere: Boolean,
    val byId: Boolean,
    val cover: FolderCover? = null,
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

/** The item whose picture stands for a folder; [thumbnailPath] is null for the phone's, which Android draws. */
data class FolderCover(val itemId: String, val thumbnailPath: String?)
