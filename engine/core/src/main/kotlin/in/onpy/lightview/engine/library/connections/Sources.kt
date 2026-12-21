// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.connections

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.source.Encryption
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
import `in`.onpy.lightview.engine.source.drive.DriveSource
import `in`.onpy.lightview.engine.source.drive.TokenProvider

/** Builds a folder's source afresh on every call: a [PhoneSource] lists only the folders there when it was made. */
class Sources internal constructor(
    private val database: CatalogDatabase,
    private val crypt: FolderCrypt,
    private val tokens: TokenProvider,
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

    internal fun at(kind: String, root: String): MediaSource =
        extra.sourceFor(kind, root)
            ?: when (FolderKind.of(kind)) {
                FolderKind.Phone -> phone()
                FolderKind.Drive -> drive(root)
                FolderKind.DriveCrypt -> crypt.keys()?.let { (config, keys) -> CryptSource(drive(root), config, keys) }
                null -> null
            } ?: NoAccess

    internal fun phone(): PhoneSource = PhoneSource(phone)

    internal fun drive(root: String): DriveSource = DriveSource(root, tokens, driveApi)

    /** Blocks on the network, as do the other browse calls. */
    fun browseTop(encryption: Encryption): Browse = browser(encryption)?.top() ?: Browse.NoConfig

    fun browse(id: String, encryption: Encryption): Browse = browser(encryption)?.open(id) ?: Browse.NoConfig

    fun browseLink(link: String, encryption: Encryption): Browse =
        browser(encryption)?.let { folders -> DriveFolders.folderIdOf(link)?.let(folders::open) ?: Browse.NotFound }
            ?: Browse.NoConfig

    private fun browser(encryption: Encryption): DriveFolders? {
        val drive = drive("root")
        return when (encryption) {
            Encryption.None -> {
                DriveFolders(drive, DriveLocation.PLAIN)
            }

            Encryption.RcloneCrypt -> {
                crypt.keys()?.let { (config, keys) ->
                    DriveFolders(drive, config.wraps?.let(DriveLocation::of), NameCipher(keys, config)::decryptFolder)
                }
            }
        }
    }

    private object NoAccess : MediaSource {
        override val root = SourceDir(id = "", path = "")

        override fun list(dir: SourceDir): Listing = Listing.Failed(SourceError.PermissionRevoked)

        override fun open(locator: String, pattern: ReadPattern): SourceFile =
            throw SourceException(SourceError.PermissionRevoked, "Import the crypt config again")

        override fun probe(locator: String): Presence = Presence.Unknown(SourceError.PermissionRevoked)
    }
}

/** Opens a folder of a kind the engine doesn't know; null leaves it to the engine. */
fun interface FolderSources {
    fun sourceFor(kind: String, root: String): MediaSource?

    companion object {
        val NONE = FolderSources { _, _ -> null }
    }
}
