// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.Manifest
import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.os.Build
import `in`.onpy.lightview.engine.android.phone.PhoneAccess
import `in`.onpy.lightview.engine.android.phone.PhoneMediaStore
import `in`.onpy.lightview.engine.common.readBytesUpTo
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.library.connections.SignInResult
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
import `in`.onpy.lightview.engine.library.folders.RemoveFolderResult
import `in`.onpy.lightview.engine.library.folders.ShowFolderResult
import `in`.onpy.lightview.engine.library.scan.ScanStatus
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.Encryption
import `in`.onpy.lightview.engine.source.FolderKind
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.cause
import `in`.onpy.lightview.engine.source.crypt.CryptConfig
import `in`.onpy.lightview.engine.source.crypt.CryptProblem
import `in`.onpy.lightview.engine.source.drive.Browse
import `in`.onpy.lightview.engine.system.status.FolderStatus
import `in`.onpy.lightview.engine.work.Start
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
import `in`.onpy.lightview.host.sources.PhoneAccessMessage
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal class SourcesHost(
    private val activity: Activity,
    private val engine: EngineCalls,
    private val requests: ActivityRequests,
    private val resolver: ContentResolver,
    private val showAppSettings: () -> Boolean,
) : SourcesApi {
    private val prefs get() = activity.getPreferences(Context.MODE_PRIVATE)

    override suspend fun account(): String? = engine { drive.account.value?.let { it.email.orEmpty() } }

    override suspend fun signIn(): SignInMessage =
        when (val result = engine { account.signIn { drive.signIn(requests::consent) } }) {
            is SignInResult.SignedIn -> SignedInMessage(result.email.orEmpty())
            SignInResult.Cancelled -> SignInCancelledMessage()
            is SignInResult.OtherAccount -> SignInOtherAccountMessage(result.expected)
            is SignInResult.Failed -> SignInFailedMessage(result.error.cause.toMessage())
        }

    override suspend fun signOut() = engine { account.signOut() }

    override suspend fun cryptRemote(): String? = engine { folders.crypt.remote() }

    override suspend fun importCrypt(): CryptImportMessage {
        // rclone.conf has no MIME type of its own: pickers show it as text or as bytes.
        val uri = requests.document("text/*", "application/octet-stream") ?: return CryptImportCancelledMessage()
        val text =
            withContext(Dispatchers.IO) {
                try {
                    resolver.openInputStream(uri)?.use { it.readBytesUpTo(MAX_CONFIG_BYTES) }?.decodeToString()
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            } ?: return CryptUnusableMessage(CryptProblemMessage.FILE_UNREADABLE)
        return engine {
            when (val parsed = folders.crypt.import(text)) {
                is CryptConfig.Parsed.Valid -> CryptImportedMessage(folders.crypt.remote().orEmpty())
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
        engine { folders.sources.browseTop(encryption.toEngine()) }.toMessage()

    override suspend fun browse(id: String, encryption: EncryptionMessage): BrowseMessage =
        engine { folders.sources.browse(id, encryption.toEngine()) }.toMessage()

    override suspend fun browseLink(link: String, encryption: EncryptionMessage): BrowseMessage =
        engine { folders.sources.browseLink(link, encryption.toEngine()) }.toMessage()

    override suspend fun addFolder(id: String, name: String, encryption: EncryptionMessage): AddFolderMessage =
        engine { folders.addDrive(id, name, encryption.toEngine()) }.toMessage()

    private fun AddFolderResult.toMessage(): AddFolderMessage =
        when (this) {
            is AddFolderResult.Added -> FolderAddedMessage(sourceId)
            is AddFolderResult.AlreadyAdded -> FolderAlreadyAddedMessage(sourceId)
            is AddFolderResult.Overlaps -> FolderOverlapsMessage(sourceId, inside)
            is AddFolderResult.FolderUnreadable -> FolderUnreadableMessage(error.cause.toMessage())
        }

    override suspend fun reconnectFolder(sourceId: Long, id: String, encryption: EncryptionMessage): AddFolderMessage =
        engine { folders.reconnect(sourceId, id, encryption.toEngine()) }.toMessage()

    override suspend fun libraryFolders(): List<LibraryFolderMessage> =
        engine { libraryFolders() }.map { it.toMessage() }

    /** As for contacts: once Android has explained and stops explaining, it no longer asks. */
    override fun phoneAccess(): PhoneAccessMessage {
        val access = PhoneMediaStore(activity).access()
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
        engine { phoneChanged() }
        return phoneAccess()
    }

    override suspend fun addPhone(): AddFolderMessage = engine { addPhone() }.toMessage()

    override suspend fun removeFolder(id: Long, fromLibrary: Boolean): Boolean =
        engine { removeFolder(id, fromLibrary) } == RemoveFolderResult.Removed

    override suspend fun notShownFolders(): List<LibraryOnlyFolderMessage> =
        engine { folders.notShown() }.map {
            LibraryOnlyFolderMessage(
                it.key,
                it.name,
                FolderKind.of(it.kind)?.encryption.toMessage(),
            )
        }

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
                photos = it.photos,
                videos = it.videos,
                folders = it.folders.toLong(),
                shown = !it.hidden,
                everywhere = it.everywhere,
                byId = it.byId,
                hiddenBelow = it.hiddenBelow,
                coverId = it.coverId,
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
        when (engine { indexNow(onMobileData) }) {
            Start.Started -> null
            Start.SignedOut -> CauseMessage.SIGNED_OUT
        }

    override suspend fun resolveHeldSweep(folderId: Long, hide: Boolean): Long =
        engine { folders.resolveHeld(folderId, hide) }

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
            encryption = encryption.toMessage(),
            onPhone = FolderKind.of(kind) == FolderKind.Phone,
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
