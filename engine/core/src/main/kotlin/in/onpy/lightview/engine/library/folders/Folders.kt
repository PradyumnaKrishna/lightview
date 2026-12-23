// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.folders
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.data.choices.FolderFold
import `in`.onpy.lightview.engine.data.choices.FolderRows
import `in`.onpy.lightview.engine.data.choices.LibraryFolder
import `in`.onpy.lightview.engine.data.choices.PHONE_KEY
import `in`.onpy.lightview.engine.data.choices.folderKey
import `in`.onpy.lightview.engine.data.db.onPhone
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.library.connections.FolderCrypt
import `in`.onpy.lightview.engine.library.connections.Sources
import `in`.onpy.lightview.engine.library.scan.Sweep
import `in`.onpy.lightview.engine.source.Encryption
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.check
import `in`.onpy.lightview.engine.source.crypt.ConfigCheck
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
    val sources: Sources,
    val crypt: FolderCrypt,
    private val sweep: Sweep,
    private val changed: () -> Unit,
    // The phone's own index for the phone's folder, a walk for any other.
    private val askReader: suspend (FolderKind?) -> Unit,
) {
    val subfolders = Subfolders(database, choices, sweep, changed)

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
     * background. A folder nested with a library folder is refused: its files would be listed twice.
     */
    suspend fun addDrive(folderId: String, name: String, encryption: Encryption): AddFolderResult {
        val kind = FolderKind.drive(encryption)
        sources.at(kind.dbValue, folderId).check()?.let { return AddFolderResult.FolderUnreadable(it) }
        overlap(folderId, database.librarySourceQueries.all().executeAsList())?.let { return it }
        return add(kind.dbValue, folderId, name, crypt.checkOf(kind, folderId))
    }

    /**
     * The next walk matches each file to the old one at the same path and size, or failing that
     * the same kind, size and modified time, so its choices and processing stay.
     */
    suspend fun reconnect(sourceId: Long, folderId: String, encryption: Encryption): AddFolderResult {
        val kind = FolderKind.drive(encryption)
        sources.at(kind.dbValue, folderId).check()?.let { return AddFolderResult.FolderUnreadable(it) }
        val others =
            database.librarySourceQueries
                .all()
                .executeAsList()
                .filter { it.id != sourceId }
        val taken = others.firstOrNull { FolderKind.of(it.kind) == kind && it.root == folderId }
        if (taken != null) return AddFolderResult.AlreadyAdded(taken.id)
        overlap(folderId, others)?.let { return it }
        val row =
            database.librarySourceQueries.byId(sourceId).executeAsOneOrNull()
                ?: return AddFolderResult.FolderUnreadable(SourceError.NotFound)
        choices.reconnectFolder(folderKey(row.kind, row.root), kind.dbValue, folderId, crypt.checkOf(kind, folderId))
        changed()
        askReader(kind)
        return AddFolderResult.Added(sourceId)
    }

    fun rename(sourceId: Long, name: DisplayName): Boolean {
        val key = database.folderKeyOf(sourceId) ?: return false
        return choices.renameFolder(key, name).also { if (it) changed() }
    }

    suspend fun add(kind: String, root: String, name: String, cryptCheck: String? = null): AddFolderResult {
        database.librarySourceQueries.byRoot(kind, root).executeAsOneOrNull()?.let {
            return AddFolderResult.AlreadyAdded(it)
        }
        choices.addFolder(kind, root, name, cryptCheck)
        changed()
        val added =
            database.librarySourceQueries.byRoot(kind, root).executeAsOneOrNull()
                ?: return AddFolderResult.FolderUnreadable(SourceError.Unknown)
        askReader(FolderKind.of(kind))
        return AddFolderResult.Added(added)
    }

    fun notShown(): List<LibraryFolder> = choices.folded().byName.filter { !it.shown }

    suspend fun show(key: String): ShowFolderResult {
        val folder = choices.folded().byName.firstOrNull { it.key == key } ?: return ShowFolderResult.NotFound
        if (FolderKind.of(folder.kind) == FolderKind.DriveCrypt) {
            val (config, keys) = crypt.keys() ?: return ShowFolderResult.NeedsConfig
            val check = folder.cryptCheck
            if (check != null &&
                !ConfigCheck.fits(config, keys, folder.root, check)
            ) {
                return ShowFolderResult.ConfigDoesNotFit
            }
        }
        choices.showFolder(key)
        val shown =
            database.librarySourceQueries.byRoot(folder.kind, folder.root).executeAsOneOrNull()
                ?: return ShowFolderResult.NotFound
        askReader(FolderKind.of(folder.kind))
        return ShowFolderResult.Shown(shown)
    }

    /** Choices and backed-up data stay, keyed by content. A running pass skips removed folders. */
    suspend fun remove(sourceId: Long, fromLibrary: Boolean): RemoveFolderResult {
        val folder =
            database.librarySourceQueries.byId(sourceId).executeAsOneOrNull() ?: return RemoveFolderResult.NotFound
        val key = folderKey(folder.kind, folder.root)
        if (!choices.removeFolder(key, fromLibrary)) return RemoveFolderResult.NotFound
        if (fromLibrary) changed()
        when (FolderKind.of(folder.kind)) {
            FolderKind.DriveCrypt -> crypt.forgetUnused()
            FolderKind.Phone -> askReader(FolderKind.Phone)
            else -> Unit
        }
        return RemoveFolderResult.Removed
    }

    fun resolveHeld(sourceId: Long, hide: Boolean): Long = sweep.resolveHeld(sourceId, hide)

    private fun overlap(folderId: String, rows: List<FolderRow>): AddFolderResult? {
        val drives = rows.filter { FolderKind.of(it.kind)?.signsIn == true }
        return when (val nesting = Nesting.of(folderId, drives.map { it.root }, sources::drive)) {
            is Nesting.Inside -> AddFolderResult.Overlaps(drives.first { it.root == nesting.root }.id, inside = true)
            is Nesting.Holds -> AddFolderResult.Overlaps(drives.first { it.root == nesting.root }.id, inside = false)
            is Nesting.Unknown -> AddFolderResult.FolderUnreadable(nesting.error)
            Nesting.Apart -> null
        }
    }
}

/** What this phone shows inside each folder, as the folder screen lists it. */
class Subfolders internal constructor(
    private val database: CatalogDatabase,
    private val choices: FolderChoices,
    private val sweep: Sweep,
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
            (
                if (path.isEmpty()) {
                    queries.filesAtRoot(sourceId).executeAsList().map {
                        Triple(it.parent_path, it.photos ?: 0, it.videos ?: 0)
                    }
                } else {
                    queries.filesUnder(sourceId, prefix, "${path}0").executeAsList().map {
                        Triple(it.parent_path.removePrefix(prefix), it.photos ?: 0, it.videos ?: 0)
                    }
                }
            ) + hidden.filter { it.startsWith(prefix) && it != path }.map { Triple(it.removePrefix(prefix), 0L, 0L) }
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
        val rows = queries.filesAtRoot(sourceId).executeAsList().associateBy { it.parent_path }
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
