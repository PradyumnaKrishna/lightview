// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.ContentResolver
import `in`.onpy.lightview.engine.android.AddFolderResult
import `in`.onpy.lightview.engine.android.Encryption
import `in`.onpy.lightview.engine.android.FolderStatus
import `in`.onpy.lightview.engine.android.Folders
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.RemoveFolderResult
import `in`.onpy.lightview.engine.android.ShowFolderResult
import `in`.onpy.lightview.engine.android.SignInResult
import `in`.onpy.lightview.engine.android.Start
import `in`.onpy.lightview.engine.crypt.CryptConfig
import `in`.onpy.lightview.engine.crypt.CryptProblem
import `in`.onpy.lightview.engine.io.readBytesUpTo
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.source.Browse
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.cause
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.host.sources.AddFolderMessage
import `in`.onpy.lightview.host.sources.BrowseAtMessage
import `in`.onpy.lightview.host.sources.BrowseFailedMessage
import `in`.onpy.lightview.host.sources.BrowseMessage
import `in`.onpy.lightview.host.sources.BrowseNoConfigMessage
import `in`.onpy.lightview.host.sources.BrowseNotFoundMessage
import `in`.onpy.lightview.host.sources.CauseMessage
import `in`.onpy.lightview.host.sources.CryptImportCancelledMessage
import `in`.onpy.lightview.host.sources.CryptImportMessage
import `in`.onpy.lightview.host.sources.CryptImportedMessage
import `in`.onpy.lightview.host.sources.CryptProblemMessage
import `in`.onpy.lightview.host.sources.CryptUnusableMessage
import `in`.onpy.lightview.host.sources.EncryptionMessage
import `in`.onpy.lightview.host.sources.FolderAddedMessage
import `in`.onpy.lightview.host.sources.FolderAlreadyAddedMessage
import `in`.onpy.lightview.host.sources.FolderOverlapsMessage
import `in`.onpy.lightview.host.sources.FolderUnreadableMessage
import `in`.onpy.lightview.host.sources.LibraryFolderMessage
import `in`.onpy.lightview.host.sources.LibraryOnlyFolderMessage
import `in`.onpy.lightview.host.sources.PickableFolderMessage
import `in`.onpy.lightview.host.sources.RenameFolderMessage
import `in`.onpy.lightview.host.sources.ScanCompleteMessage
import `in`.onpy.lightview.host.sources.ScanFailedMessage
import `in`.onpy.lightview.host.sources.ScanIncompleteMessage
import `in`.onpy.lightview.host.sources.ScanListingMessage
import `in`.onpy.lightview.host.sources.ScanMessage
import `in`.onpy.lightview.host.sources.ShowFolderMessage
import `in`.onpy.lightview.host.sources.ShowSubfolderMessage
import `in`.onpy.lightview.host.sources.SignInCancelledMessage
import `in`.onpy.lightview.host.sources.SignInFailedMessage
import `in`.onpy.lightview.host.sources.SignInMessage
import `in`.onpy.lightview.host.sources.SignInOtherAccountMessage
import `in`.onpy.lightview.host.sources.SignedInMessage
import `in`.onpy.lightview.host.sources.SourcesApi
import `in`.onpy.lightview.host.sources.SubfolderMessage
import java.io.IOException

/** Drive sign-in and the library's folders over contract v2. */
internal class SourcesHost(
    private val engine: () -> LightViewEngine,
    private val requests: ActivityRequests,
    private val resolver: ContentResolver,
) : SourcesApi {
    override suspend fun account(): String? = io { engine().drive.account.value }

    override suspend fun signIn(): SignInMessage =
        when (val result = engine().signIn(requests::consent)) {
            is SignInResult.SignedIn -> SignedInMessage(result.email)
            SignInResult.Cancelled -> SignInCancelledMessage()
            is SignInResult.OtherAccount -> SignInOtherAccountMessage(result.expected)
            is SignInResult.Failed -> SignInFailedMessage(result.error.cause.toMessage())
        }

    override suspend fun signOut() = engine().drive.signOut()

    override suspend fun cryptRemote(): String? = io { engine().folders.cryptRemote() }

    override suspend fun importCrypt(): CryptImportMessage {
        // rclone.conf has no MIME type of its own: pickers show it as text or as bytes.
        val uri = requests.document("text/*", "application/octet-stream") ?: return CryptImportCancelledMessage()
        return io {
            val text =
                try {
                    resolver.openInputStream(uri)?.use { it.readBytesUpTo(MAX_CONFIG_BYTES) }?.decodeToString()
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                } ?: return@io CryptUnusableMessage(CryptProblemMessage.FILE_UNREADABLE)
            when (val parsed = engine().folders.importCrypt(text)) {
                is CryptConfig.Parsed.Valid -> CryptImportedMessage(engine().folders.cryptRemote().orEmpty())
                is CryptConfig.Parsed.Invalid -> parsed.problem.toMessage()
            }
        }
    }

    private fun CryptProblem.toMessage() =
        when (this) {
            CryptProblem.EncryptedConfig -> {
                CryptUnusableMessage(CryptProblemMessage.ENCRYPTED_CONFIG)
            }

            is CryptProblem.NoSuchRemote -> {
                CryptUnusableMessage(CryptProblemMessage.NO_SUCH_REMOTE, subject = remote)
            }

            CryptProblem.NoCryptRemote -> {
                CryptUnusableMessage(CryptProblemMessage.NO_CRYPT_REMOTE)
            }

            CryptProblem.SeveralRemotes -> {
                CryptUnusableMessage(CryptProblemMessage.SEVERAL_REMOTES)
            }

            CryptProblem.NoPassword -> {
                CryptUnusableMessage(CryptProblemMessage.NO_PASSWORD)
            }

            CryptProblem.UnknownNameMode -> {
                CryptUnusableMessage(CryptProblemMessage.UNKNOWN_NAME_MODE)
            }

            is CryptProblem.UnsupportedEncoding -> {
                CryptUnusableMessage(CryptProblemMessage.UNSUPPORTED_ENCODING, subject = encoding)
            }

            is CryptProblem.CantCheck -> {
                CryptUnusableMessage(CryptProblemMessage.CANT_CHECK, subject = folder, cause = error.cause.toMessage())
            }

            is CryptProblem.DoesNotOpen -> {
                CryptUnusableMessage(CryptProblemMessage.DOES_NOT_OPEN_FOLDER, subject = folder)
            }

            CryptProblem.DoesNotOpenLibrary -> {
                CryptUnusableMessage(CryptProblemMessage.DOES_NOT_OPEN_LIBRARY)
            }
        }

    override suspend fun browseTop(encryption: EncryptionMessage): BrowseMessage =
        io { engine().folders.browseTop(encryption.toEngine()).toMessage() }

    override suspend fun browse(id: String, encryption: EncryptionMessage): BrowseMessage =
        io { engine().folders.browse(id, encryption.toEngine()).toMessage() }

    override suspend fun browseLink(link: String, encryption: EncryptionMessage): BrowseMessage =
        io { engine().folders.browseLink(link, encryption.toEngine()).toMessage() }

    override suspend fun addFolder(id: String, name: String, encryption: EncryptionMessage): AddFolderMessage =
        engine().addDriveFolder(id, name, encryption.toEngine()).toMessage()

    private fun AddFolderResult.toMessage(): AddFolderMessage =
        when (this) {
            is AddFolderResult.Added -> FolderAddedMessage(sourceId)
            is AddFolderResult.AlreadyAdded -> FolderAlreadyAddedMessage(sourceId)
            is AddFolderResult.Overlaps -> FolderOverlapsMessage(sourceId, inside)
            is AddFolderResult.FolderUnreadable -> FolderUnreadableMessage(error.cause.toMessage())
        }

    override suspend fun reconnectFolder(sourceId: Long, id: String, encryption: EncryptionMessage): AddFolderMessage =
        engine().reconnectFolder(sourceId, id, encryption.toEngine()).toMessage()

    override suspend fun libraryFolders(): List<LibraryFolderMessage> =
        io { engine().libraryFolders() }.map { it.toMessage() }

    override suspend fun removeFolder(id: Long, fromLibrary: Boolean): Boolean =
        io { engine().folders.remove(id, fromLibrary) } == RemoveFolderResult.Removed

    override suspend fun notShownFolders(): List<LibraryOnlyFolderMessage> =
        io { engine().folders.notShown() }.map {
            LibraryOnlyFolderMessage(
                it.key,
                it.name,
                if (it.kind == Folders.KIND_CRYPT) EncryptionMessage.CRYPT else EncryptionMessage.PLAIN,
            )
        }

    override suspend fun showFolder(key: String): ShowFolderMessage =
        when (engine().showFolder(key)) {
            is ShowFolderResult.Shown -> ShowFolderMessage.SHOWN
            ShowFolderResult.NotFound -> ShowFolderMessage.NOT_FOUND
            ShowFolderResult.NeedsConfig -> ShowFolderMessage.NEEDS_CONFIG
            ShowFolderResult.ConfigDoesNotFit -> ShowFolderMessage.CONFIG_DOES_NOT_FIT
        }

    override suspend fun renameFolder(id: Long, name: String): RenameFolderMessage {
        // Folder names follow album names' rule: trimmed, 1 to 100 characters.
        val valid = AlbumName.parse(name) ?: return RenameFolderMessage.INVALID_NAME
        return if (io {
                engine().folders.rename(
                    id,
                    valid,
                )
            }
        ) {
            RenameFolderMessage.RENAMED
        } else {
            RenameFolderMessage.NOT_FOUND
        }
    }

    override suspend fun subfolders(folderId: Long, path: String): List<SubfolderMessage> =
        io { engine().folders.subfolders(folderId, path) }.map {
            SubfolderMessage(
                name = it.name,
                path = it.path,
                photos = it.photos,
                videos = it.videos,
                folders = it.folders.toLong(),
                shown = !it.hidden,
                everywhere = it.everywhere,
                byId = it.byId,
                hiddenBelow = it.hiddenBelow,
            )
        }

    // Only a path the folder's subfolders list, asked of its parent: never the root, never
    // a path the app made up, so the scanner gets a folder that is there.
    override suspend fun showSubfolder(
        folderId: Long,
        path: String,
        shown: Boolean,
        everywhere: Boolean,
    ): ShowSubfolderMessage =
        io {
            val engine = engine()
            when {
                !engine.folders.exists(folderId) -> {
                    ShowSubfolderMessage.NOT_FOUND
                }

                engine.folders.subfolders(folderId, path.substringBeforeLast('/', "")).none { it.path == path } -> {
                    ShowSubfolderMessage.NO_SUCH_SUBFOLDER
                }

                engine.folders.showSubfolder(folderId, path, shown, everywhere) -> {
                    ShowSubfolderMessage.DONE
                }

                else -> {
                    ShowSubfolderMessage.NO_SUCH_SUBFOLDER
                }
            }
        }

    override suspend fun indexNow(onMobileData: Boolean): CauseMessage? =
        when (engine().indexNow(onMobileData)) {
            Start.Started -> null
            Start.SignedOut -> CauseMessage.SIGNED_OUT
        }

    override suspend fun resolveHeldSweep(folderId: Long, hide: Boolean): Long =
        engine().resolveHeldSweep(folderId, hide)

    private fun EncryptionMessage.toEngine() =
        when (this) {
            EncryptionMessage.PLAIN -> Encryption.None
            EncryptionMessage.CRYPT -> Encryption.RcloneCrypt
        }

    private fun Browse.toMessage(): BrowseMessage =
        when (this) {
            is Browse.At -> BrowseAtMessage(id, folders.map { PickableFolderMessage(it.id, it.name) })
            Browse.NotFound -> BrowseNotFoundMessage()
            Browse.NoConfig -> BrowseNoConfigMessage()
            is Browse.Failed -> BrowseFailedMessage(error.cause.toMessage())
        }

    private fun FolderStatus.toMessage() =
        LibraryFolderMessage(
            id = id,
            name = displayName,
            encryption = if (encryption == Encryption.RcloneCrypt) EncryptionMessage.CRYPT else EncryptionMessage.PLAIN,
            photos = presentFiles - videos,
            videos = videos,
            missing = missingFiles,
            unreadable = unreadableFiles,
            awaitingDetails = pendingMetadata,
            scan = scanMessage(),
        )

    private fun FolderStatus.scanMessage(): ScanMessage {
        val scan = lastScan ?: return ScanListingMessage(found = 0)
        val at = (scan.finishedAt ?: scan.startedAt).toEpochMilli()
        return when (scan.status) {
            ScanStatus.Running -> ScanListingMessage(scan.seen, scan.cause?.cause?.toMessage())
            ScanStatus.Complete -> ScanCompleteMessage(at, scan.added, scan.changed, scan.missing)
            ScanStatus.Incomplete, ScanStatus.Interrupted -> ScanIncompleteMessage(at)
            ScanStatus.Failed -> ScanFailedMessage((scan.cause ?: SourceError.Unknown).cause.toMessage())
        }
    }

    private companion object {
        /** An rclone.conf is a few KB; anything far larger is not one. */
        const val MAX_CONFIG_BYTES = 1 shl 20
    }
}

private fun Cause.toMessage() =
    when (this) {
        Cause.Offline -> CauseMessage.OFFLINE
        Cause.SignedOut -> CauseMessage.SIGNED_OUT
        Cause.NoPermission -> CauseMessage.NO_PERMISSION
        Cause.NoSpace -> CauseMessage.NO_SPACE
        Cause.Unreadable -> CauseMessage.UNREADABLE
        Cause.Unknown -> CauseMessage.UNKNOWN
    }
