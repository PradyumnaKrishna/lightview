// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.Manifest
import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.os.Build
import `in`.onpy.lightview.engine.android.phone.PhoneMediaStore
import `in`.onpy.lightview.engine.data.db.ScanStatus
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.library.connections.CryptImport
import `in`.onpy.lightview.engine.library.connections.CryptRemote
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
import `in`.onpy.lightview.engine.library.folders.FolderCover
import `in`.onpy.lightview.engine.library.folders.RemoveFolderResult
import `in`.onpy.lightview.engine.library.folders.ReplaceConfigResult
import `in`.onpy.lightview.engine.library.folders.ShowFolderResult
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.Encryption
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.PhoneAccess
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.cause
import `in`.onpy.lightview.engine.source.crypt.CryptProblem
import `in`.onpy.lightview.engine.source.drive.Browse
import `in`.onpy.lightview.engine.source.drive.DrivePlace
import `in`.onpy.lightview.engine.source.folderCause
import `in`.onpy.lightview.engine.system.status.FolderStatus
import `in`.onpy.lightview.engine.work.Start
import `in`.onpy.lightview.host.sources.AddFolderMessage
import `in`.onpy.lightview.host.sources.BrowseAtMessage
import `in`.onpy.lightview.host.sources.BrowseFailedMessage
import `in`.onpy.lightview.host.sources.BrowseMessage
import `in`.onpy.lightview.host.sources.BrowseNoConfigMessage
import `in`.onpy.lightview.host.sources.BrowseNotFoundMessage
import `in`.onpy.lightview.host.sources.CauseMessage
import `in`.onpy.lightview.host.sources.CoverMessage
import `in`.onpy.lightview.host.sources.CryptCantCheckMessage
import `in`.onpy.lightview.host.sources.CryptDoesNotOpenMessage
import `in`.onpy.lightview.host.sources.CryptImportCancelledMessage
import `in`.onpy.lightview.host.sources.CryptImportMessage
import `in`.onpy.lightview.host.sources.CryptImportedMessage
import `in`.onpy.lightview.host.sources.CryptProblemMessage
import `in`.onpy.lightview.host.sources.CryptRemoteMessage
import `in`.onpy.lightview.host.sources.CryptReplacedMessage
import `in`.onpy.lightview.host.sources.CryptUnusableMessage
import `in`.onpy.lightview.host.sources.DrivePlaceMessage
import `in`.onpy.lightview.host.sources.EncryptionMessage
import `in`.onpy.lightview.host.sources.FolderAddedMessage
import `in`.onpy.lightview.host.sources.FolderAlreadyAddedMessage
import `in`.onpy.lightview.host.sources.FolderInLibraryMessage
import `in`.onpy.lightview.host.sources.FolderOverlapsMessage
import `in`.onpy.lightview.host.sources.FolderUnreadableMessage
import `in`.onpy.lightview.host.sources.LibraryFolderMessage
import `in`.onpy.lightview.host.sources.LibraryOnlyFolderMessage
import `in`.onpy.lightview.host.sources.PhoneAccessMessage
import `in`.onpy.lightview.host.sources.PickableFolderMessage
import `in`.onpy.lightview.host.sources.RenameFolderMessage
import `in`.onpy.lightview.host.sources.ReplaceCryptMessage
import `in`.onpy.lightview.host.sources.ScanCompleteMessage
import `in`.onpy.lightview.host.sources.ScanFailedMessage
import `in`.onpy.lightview.host.sources.ScanIncompleteMessage
import `in`.onpy.lightview.host.sources.ScanListingMessage
import `in`.onpy.lightview.host.sources.ScanMessage
import `in`.onpy.lightview.host.sources.ShowFolderMessage
import `in`.onpy.lightview.host.sources.ShowSubfolderMessage
import `in`.onpy.lightview.host.sources.SourcesApi
import `in`.onpy.lightview.host.sources.SubfolderMessage

internal class SourcesHost(
    private val activity: Activity,
    private val engine: EngineCalls,
    private val requests: ActivityRequests,
    private val resolver: ContentResolver,
    private val showAppSettings: () -> Boolean,
) : SourcesApi {
    private val prefs get() = activity.getPreferences(Context.MODE_PRIVATE)

    override suspend fun importCrypt(): CryptImportMessage {
        // rclone.conf has no MIME type of its own: pickers show it as text or as bytes.
        val uri = requests.document("text/*", "application/octet-stream") ?: return CryptImportCancelledMessage()
        val text =
            engine { resolver.readSmall(uri) } ?: return CryptUnusableMessage(CryptProblemMessage.FILE_UNREADABLE)
        return when (val imported = engine { folders.crypt.import(text) }) {
            is CryptImport.Remotes -> {
                CryptImportedMessage(imported.remotes.map { it.toMessage() })
            }

            is CryptImport.Unusable -> {
                imported.problem.toMessage()
            }
        }
    }

    override suspend fun replaceCrypt(folderId: Long, cryptKey: String): ReplaceCryptMessage =
        when (val replaced = engine { folders.encrypted.replace(folderId, cryptKey) }) {
            ReplaceConfigResult.Replaced -> CryptReplacedMessage()
            ReplaceConfigResult.DoesNotOpen, ReplaceConfigResult.NotFound -> CryptDoesNotOpenMessage()
            is ReplaceConfigResult.CantCheck -> CryptCantCheckMessage(replaced.error.cause.toMessage())
        }

    override suspend fun browseTop(account: String, cryptKey: String?): BrowseMessage =
        engine { folders.sources.browseTop(account, cryptKey) }.toMessage()

    override suspend fun browse(account: String, id: String, cryptKey: String?): BrowseMessage =
        engine { folders.sources.browse(account, id, cryptKey) }.toMessage()

    override suspend fun browseLink(account: String, link: String, cryptKey: String?): BrowseMessage =
        engine { folders.sources.browseLink(account, link, cryptKey) }.toMessage()

    override suspend fun addFolder(account: String, id: String, name: String, cryptKey: String?): AddFolderMessage =
        engine { folders.addDrive(account, id, name, cryptKey) }.toMessage()

    private fun AddFolderResult.toMessage(): AddFolderMessage =
        when (this) {
            is AddFolderResult.Added -> FolderAddedMessage()
            is AddFolderResult.AlreadyAdded -> FolderAlreadyAddedMessage()
            is AddFolderResult.Overlaps -> FolderOverlapsMessage(inside)
            AddFolderResult.InLibrary -> FolderInLibraryMessage()
            is AddFolderResult.FolderUnreadable -> FolderUnreadableMessage(error.cause.toMessage())
        }

    override suspend fun reconnectFolder(
        sourceId: Long,
        account: String,
        id: String,
        cryptKey: String?,
    ): AddFolderMessage = engine { folders.reconnect(sourceId, account, id, cryptKey) }.toMessage()

    override suspend fun libraryFolders(): List<LibraryFolderMessage> =
        engine {
            status.folders().map {
                it.toMessage(
                    folders.accountOf(it.id),
                    folders.encrypted.configOf(it.id),
                )
            }
        }

    /** As for contacts: once Android has explained and stops explaining, it no longer asks. */
    override fun phoneAccess(): PhoneAccessMessage {
        val access = PhoneMediaStore(activity).access
        val explains = activity.shouldShowRequestPermissionRationale(PHOTOS.first())
        return when {
            access == PhoneAccess.Full -> PhoneAccessMessage.FULL
            access == PhoneAccess.Partial -> PhoneAccessMessage.PARTIAL
            explains -> PhoneAccessMessage.ASK.also { prefs.edit().putBoolean(PHOTOS_EXPLAINED, true).apply() }
            prefs.contains(PHOTOS_EXPLAINED) -> PhoneAccessMessage.SETTINGS
            else -> PhoneAccessMessage.ASK
        }
    }

    override suspend fun askForPhotos(): PhoneAccessMessage {
        if (phoneAccess() == PhoneAccessMessage.SETTINGS) showAppSettings() else requests.permissions(PHOTOS)
        engine { phoneChanged(reselected = true) }
        return phoneAccess()
    }

    override suspend fun addPhone(): AddFolderMessage = engine { folders.addPhone() }.toMessage()

    override suspend fun removeFolder(id: Long, fromLibrary: Boolean): Boolean =
        engine { folders.remove(id, fromLibrary) } == RemoveFolderResult.Removed

    override suspend fun notShownFolders(): List<LibraryOnlyFolderMessage> =
        engine { folders.notShown() }.map { LibraryOnlyFolderMessage(it.key, it.name) }

    override suspend fun showFolder(key: String): ShowFolderMessage =
        when (engine { folders.show(key) }) {
            is ShowFolderResult.Shown -> ShowFolderMessage.SHOWN
            ShowFolderResult.NotFound -> ShowFolderMessage.NOT_FOUND
            ShowFolderResult.NeedsConfig -> ShowFolderMessage.NEEDS_CONFIG
            ShowFolderResult.ConfigDoesNotFit -> ShowFolderMessage.CONFIG_DOES_NOT_FIT
        }

    override suspend fun renameFolder(id: Long, name: String): RenameFolderMessage {
        val valid = DisplayName.parse(name) ?: return RenameFolderMessage.INVALID_NAME
        return if (engine { folders.rename(id, valid) }) RenameFolderMessage.RENAMED else RenameFolderMessage.NOT_FOUND
    }

    override suspend fun subfolders(folderId: Long, path: String): List<SubfolderMessage> =
        engine { folders.subfolders.subfolders(folderId, path) }.map {
            SubfolderMessage(
                name = it.name,
                path = it.path,
                shown = !it.hidden,
                everywhere = it.everywhere,
                byId = it.byId,
                cover = it.cover?.toMessage(),
            )
        }

    // Only a path the folder's subfolders list: never the root, never a path the app made up, so the
    // scanner gets a folder that is there.
    override suspend fun showSubfolder(
        folderId: Long,
        path: String,
        shown: Boolean,
        everywhere: Boolean,
    ): ShowSubfolderMessage =
        engine {
            when {
                !folders.subfolders.exists(folderId) -> {
                    ShowSubfolderMessage.NOT_FOUND
                }

                !folders.subfolders.lists(folderId, path) -> {
                    ShowSubfolderMessage.NO_SUCH_SUBFOLDER
                }

                folders.subfolders.show(folderId, path, shown, everywhere) -> {
                    ShowSubfolderMessage.DONE
                }

                else -> {
                    ShowSubfolderMessage.NO_SUCH_SUBFOLDER
                }
            }
        }

    override suspend fun indexNow(onMobileData: Boolean): CauseMessage? =
        when (engine { now.check(onMobileData) }) {
            Start.Started -> null
            Start.SignedOut -> CauseMessage.SIGNED_OUT
        }

    override suspend fun resolveHeldSweep(folderId: Long, hide: Boolean): Long =
        engine { folders.subfolders.resolveHeld(folderId, hide) }

    private fun Browse.toMessage(): BrowseMessage =
        when (this) {
            is Browse.At -> {
                BrowseAtMessage(
                    id = id,
                    place = place?.toMessage(),
                    name = name,
                    folders = folders.map { PickableFolderMessage(it.id, it.name, it.place?.toMessage()) },
                )
            }

            Browse.NotFound -> {
                BrowseNotFoundMessage()
            }

            Browse.NoConfig -> {
                BrowseNoConfigMessage()
            }

            is Browse.Failed -> {
                BrowseFailedMessage(error.cause.toMessage())
            }
        }

    private fun FolderStatus.toMessage(account: String?, crypt: CryptRemote?) =
        LibraryFolderMessage(
            id = id,
            name = displayName,
            encryption = encryption.toMessage(),
            onPhone = FolderKind.of(kind) == FolderKind.Phone,
            photos = presentFiles - videos,
            videos = videos,
            awaitingDetails = pendingMetadata,
            scan = scanMessage(),
            shared = shared,
            account = account,
            crypt = crypt?.toMessage(),
        )

    private fun FolderStatus.scanMessage(): ScanMessage {
        val scan = lastScan ?: return ScanListingMessage()
        val at = (scan.finishedAt ?: scan.startedAt).toEpochMilli()
        return when (scan.status) {
            ScanStatus.Running -> ScanListingMessage(scan.cause?.folderCause?.toMessage())
            ScanStatus.Complete -> ScanCompleteMessage(at)
            ScanStatus.Incomplete, ScanStatus.Interrupted -> ScanIncompleteMessage(at)
            ScanStatus.Failed -> ScanFailedMessage((scan.cause ?: SourceError.Unknown).folderCause.toMessage())
        }
    }

    private companion object {
        const val PHOTOS_EXPLAINED = "photosExplained"

        val PHOTOS =
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                    listOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                        Manifest.permission.ACCESS_MEDIA_LOCATION,
                    )
                }

                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    listOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.ACCESS_MEDIA_LOCATION,
                    )
                }

                else -> {
                    listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
                }
            }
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

private fun Encryption?.toMessage() =
    if (this == Encryption.RcloneCrypt) EncryptionMessage.CRYPT else EncryptionMessage.PLAIN

private fun CryptRemote.toMessage() = CryptRemoteMessage(key, name, wraps)

private fun FolderCover.toMessage() = CoverMessage(itemId, thumbnailPath)

private fun CryptProblem.toMessage(): CryptUnusableMessage =
    when (this) {
        CryptProblem.EncryptedConfig -> {
            CryptUnusableMessage(CryptProblemMessage.ENCRYPTED_CONFIG)
        }

        CryptProblem.NoPassword -> {
            CryptUnusableMessage(CryptProblemMessage.NO_PASSWORD)
        }

        CryptProblem.UnknownNameMode -> {
            CryptUnusableMessage(CryptProblemMessage.UNKNOWN_NAME_MODE)
        }

        is CryptProblem.UnsupportedEncoding -> {
            CryptUnusableMessage(CryptProblemMessage.UNSUPPORTED_ENCODING, encoding)
        }

        CryptProblem.NoCryptRemote -> {
            CryptUnusableMessage(CryptProblemMessage.NO_CRYPT_REMOTE)
        }
    }

private fun DrivePlace.toMessage(): DrivePlaceMessage =
    when (this) {
        DrivePlace.Start -> DrivePlaceMessage.START
        DrivePlace.MyDrive -> DrivePlaceMessage.MY_DRIVE
        DrivePlace.SharedDrives -> DrivePlaceMessage.SHARED_DRIVES
        DrivePlace.SharedWithMe -> DrivePlaceMessage.SHARED_WITH_ME
    }
