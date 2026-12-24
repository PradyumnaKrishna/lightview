// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.data.choices.FolderAccess
import `in`.onpy.lightview.engine.data.choices.FolderChoices
import `in`.onpy.lightview.engine.data.choices.folder
import `in`.onpy.lightview.engine.data.choices.folderKey
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.Listing
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.PhoneMedia
import `in`.onpy.lightview.engine.source.PhoneSource
import `in`.onpy.lightview.engine.source.Presence
import `in`.onpy.lightview.engine.source.ReadPattern
import `in`.onpy.lightview.engine.source.SourceDir
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.source.SourceFile
import `in`.onpy.lightview.engine.source.crypt.CryptSource
import `in`.onpy.lightview.engine.source.crypt.NameCipher
import `in`.onpy.lightview.engine.source.drive.Browse
import `in`.onpy.lightview.engine.source.drive.DriveFolders
import `in`.onpy.lightview.engine.source.drive.DriveLocation
import `in`.onpy.lightview.engine.source.drive.DrivePlace
import `in`.onpy.lightview.engine.source.drive.DrivePlaces
import `in`.onpy.lightview.engine.source.drive.DriveSource

/** Builds a folder's source afresh on every call: a [PhoneSource] lists only the folders there when it was made. */
class Sources internal constructor(
    private val database: CatalogDatabase,
    private val choices: FolderChoices,
    private val crypt: CryptConfigs,
    private val accounts: Accounts,
    private val driveApi: String,
    private val phone: PhoneMedia,
    private val extra: FolderSources,
) {
    internal fun of(sourceId: Long): MediaSource =
        database.librarySourceQueries
            .byId(sourceId)
            .executeAsOneOrNull()
            ?.let { at(it.kind, it.root) }
            ?: NoAccess

    /** As the library's choices say the folder at [root] is read. */
    internal fun at(kind: String, root: String): MediaSource {
        val folder = choices.folder(folderKey(kind, root))
        return at(kind, root, FolderAccess(folder?.account, folder?.let(crypt::keyFor), null))
    }

    internal fun at(kind: String, root: String, access: FolderAccess): MediaSource =
        extra.sourceFor(kind, root)
            ?: when (FolderKind.of(kind)) {
                FolderKind.Phone -> {
                    phone()
                }

                FolderKind.Drive -> {
                    drive(root, access.account)
                }

                FolderKind.DriveCrypt -> {
                    access.crypt?.let(crypt::keys)?.let { (config, keys) ->
                        CryptSource(drive(root, access.account), config, keys)
                    } ?: NoConfig
                }

                null -> {
                    null
                }
            } ?: NoAccess

    internal fun phone(): PhoneSource = PhoneSource(phone)

    internal fun drive(root: String, account: String?): DriveSource =
        DriveSource(root, accounts.tokens(account), driveApi)

    /** My Drive by its own ID, as its alias names every account's. Blocks on the network; throws [SourceException]. */
    internal fun ownId(account: String?, folderId: String): String =
        if (folderId == DrivePlace.MyDrive.id) drive(folderId, account).rootId else folderId

    /** Blocks on the network, as do the other browse calls. [crypt] null browses plain. */
    fun browseTop(account: String, crypt: String?): Browse = browser(account, crypt)?.top() ?: Browse.NoConfig

    fun browse(account: String, id: String, crypt: String?): Browse =
        browser(account, crypt)?.open(id) ?: Browse.NoConfig

    fun browseLink(account: String, link: String, crypt: String?): Browse =
        browser(account, crypt)?.let { folders ->
            DriveFolders.folderIdOf(link)?.let(folders::openLinked) ?: Browse.NotFound
        } ?: Browse.NoConfig

    private fun browser(account: String, key: String?): DriveFolders? {
        val drive = drive("root", account)
        val places = DrivePlaces(accounts.tokens(account), driveApi)
        if (key == null) return DriveFolders(drive, places, DriveLocation.PLAIN)
        return crypt.keys(key)?.let { (config, keys) ->
            DriveFolders(drive, places, config.wraps?.let(DriveLocation::of), NameCipher(keys, config)::decryptFolder)
        }
    }

    /** An encrypted folder this phone has no config for: importing one mends it, not reconnecting. */
    private object NoConfig : Unreadable(SourceError.KeyMismatch)

    private object NoAccess : Unreadable(SourceError.PermissionRevoked)

    private open class Unreadable(private val error: SourceError) : MediaSource {
        override val root = SourceDir(id = "", path = "")

        override fun list(dir: SourceDir): Listing = Listing.Failed(error)

        override fun open(locator: String, pattern: ReadPattern): SourceFile =
            throw SourceException(error, "The folder can't be opened")

        override fun probe(locator: String): Presence = Presence.Unknown(error)
    }
}

/** Opens a folder of a kind the engine doesn't know; null leaves it to the engine. */
fun interface FolderSources {
    fun sourceFor(kind: String, root: String): MediaSource?

    companion object {
        val NONE = FolderSources { _, _ -> null }
    }
}
