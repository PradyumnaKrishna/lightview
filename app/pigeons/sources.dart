// SPDX-License-Identifier: GPL-3.0-or-later
//
// Regenerate: dart run pigeon --input pigeons/sources.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/sources.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/sources/Sources.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.sources'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum CauseMessage { offline, signedOut, noPermission, noSpace, unreadable, unknown }

enum EncryptionMessage { plain, crypt }

/// What browsing passes through that is no folder, so can't be added; the app names it.
enum DrivePlaceMessage { start, myDrive, sharedDrives, sharedWithMe }

class PickableFolderMessage {
  PickableFolderMessage({required this.id, required this.name, this.place});
  String id;

  /// Empty for a [place].
  String name;
  DrivePlaceMessage? place;
}

sealed class BrowseMessage {}

class BrowseAtMessage extends BrowseMessage {
  BrowseAtMessage({required this.id, required this.folders, this.place, this.name});
  String id;

  /// Known only for a pasted link's folder.
  String? name;
  DrivePlaceMessage? place;
  List<PickableFolderMessage> folders;
}

class BrowseNotFoundMessage extends BrowseMessage {}

class BrowseNoConfigMessage extends BrowseMessage {}

class BrowseFailedMessage extends BrowseMessage {
  BrowseFailedMessage({required this.cause});
  CauseMessage cause;
}

sealed class CryptImportMessage {}

/// [wraps] is the remote and path it keeps its files in, as the file says.
class CryptRemoteMessage {
  CryptRemoteMessage({required this.key, required this.name, required this.wraps});
  String key;
  String name;
  String wraps;
}

/// Every crypt remote in the file; one imported before keeps its key.
class CryptImportedMessage extends CryptImportMessage {
  CryptImportedMessage({required this.remotes});
  List<CryptRemoteMessage> remotes;
}

enum CryptProblemMessage {
  fileUnreadable,
  encryptedConfig,
  noCryptRemote,
  noPassword,
  unknownNameMode,
  unsupportedEncoding,
}

/// [encoding] only for [CryptProblemMessage.unsupportedEncoding].
class CryptUnusableMessage extends CryptImportMessage {
  CryptUnusableMessage({required this.problem});
  CryptProblemMessage problem;
  String? encoding;
}

class CryptImportCancelledMessage extends CryptImportMessage {}

sealed class ReplaceCryptMessage {}

class CryptReplacedMessage extends ReplaceCryptMessage {}

/// The folder stays on the config it had.
class CryptDoesNotOpenMessage extends ReplaceCryptMessage {}

class CryptCantCheckMessage extends ReplaceCryptMessage {
  CryptCantCheckMessage({required this.cause});
  CauseMessage cause;
}

sealed class AddFolderMessage {}

class FolderAddedMessage extends AddFolderMessage {}

class FolderAlreadyAddedMessage extends AddFolderMessage {}

/// In the library through another account or config, and not shown here.
class FolderInLibraryMessage extends AddFolderMessage {}

/// Its files would be listed twice: it is [inside] a library folder, or holds one.
class FolderOverlapsMessage extends AddFolderMessage {
  FolderOverlapsMessage({required this.inside});
  bool inside;
}

class FolderUnreadableMessage extends AddFolderMessage {
  FolderUnreadableMessage({required this.cause});
  CauseMessage cause;
}

sealed class ScanMessage {}

/// [waitingFor] says why when the folder itself stopped answering, else null.
class ScanListingMessage extends ScanMessage {
  ScanListingMessage({this.waitingFor});
  CauseMessage? waitingFor;
}

/// [at] in epoch ms.
class ScanCompleteMessage extends ScanMessage {
  ScanCompleteMessage({required this.at});
  int at;
}

/// Nothing was marked missing.
class ScanIncompleteMessage extends ScanMessage {
  ScanIncompleteMessage({required this.at});
  int at;
}

class ScanFailedMessage extends ScanMessage {
  ScanFailedMessage({required this.cause});
  CauseMessage cause;
}

/// The item whose picture stands for a folder; [thumbnailPath] is null for the phone's, which Android draws.
class CoverMessage {
  CoverMessage({required this.itemId, this.thumbnailPath});
  String itemId;
  String? thumbnailPath;
}

class LibraryFolderMessage {
  LibraryFolderMessage({
    required this.id,
    required this.name,
    required this.encryption,
    required this.onPhone,
    required this.photos,
    required this.videos,
    required this.awaitingDetails,
    required this.scan,
    required this.shared,
    this.account,
    this.crypt,
  });

  int id;
  String name;
  EncryptionMessage encryption;

  /// The email of the Google account it reads through; null for the phone's.
  String? account;

  /// The config that opens an encrypted folder; null while this phone has none that does.
  CryptRemoteMessage? crypt;

  /// The phone's own photos rather than a cloud folder; its [name] is not for showing.
  bool onPhone;

  /// Present files, outside the subfolders hidden on this phone.
  int photos;
  int videos;
  int awaitingDetails;
  ScanMessage scan;

  /// Someone else's folder, shared with [account].
  bool shared;
}

class SubfolderMessage {
  SubfolderMessage({
    required this.name,
    required this.path,
    required this.shown,
    required this.everywhere,
    required this.byId,
  });
  String name;
  String path;

  /// False when hidden here: its own files leave the library and are read no further. Folders inside keep
  /// their own choice.
  bool shown;

  /// Hidden by Drive folder ID on every device ([shown] is false too).
  bool everywhere;
  bool byId;

  /// Of the newest photo in it or the folders inside, hidden or not.
  CoverMessage? cover;
}

class LibraryOnlyFolderMessage {
  LibraryOnlyFolderMessage({required this.key, required this.name});
  String key;
  String name;
}

/// [partial]: only photos the user picked. [settings]: Android no longer asks, so only its settings can grant it.
enum PhoneAccessMessage { full, partial, ask, settings }

enum ShowFolderMessage { shown, notFound, needsConfig, configDoesNotFit }

enum RenameFolderMessage { renamed, notFound, invalidName }

enum ShowSubfolderMessage { done, notFound, noSuchSubfolder }

@HostApi()
abstract class SourcesApi {
  /// Keeps every crypt remote of an rclone.conf the user picks.
  @async
  CryptImportMessage importCrypt();

  /// Opens an encrypted library folder with another imported config, once it reads the folder's files.
  @async
  ReplaceCryptMessage replaceCrypt(int folderId, String cryptKey);

  /// [cryptKey] is an imported config's to browse decrypted, null to browse plain; so for the calls below.
  @async
  BrowseMessage browseTop(String account, String? cryptKey);

  @async
  BrowseMessage browse(String account, String id, String? cryptKey);

  @async
  BrowseMessage browseLink(String account, String link, String? cryptKey);

  @async
  AddFolderMessage addFolder(String account, String id, String name, String? cryptKey);

  /// Its photos stay, matched by the walk; from then on it reads through [account].
  @async
  AddFolderMessage reconnectFolder(int sourceId, String account, String id, String? cryptKey);

  @async
  List<LibraryFolderMessage> libraryFolders();

  PhoneAccessMessage phoneAccess();

  /// Android's own dialog, or the app's settings once it no longer asks. Asked again with partial access,
  /// it lets the user pick more photos.
  @async
  PhoneAccessMessage askForPhotos();

  /// Adds this phone's photos to the library here; they never show on other devices.
  @async
  AddFolderMessage addPhone();

  /// With [fromLibrary], removes it on every device; choices and backups stay. False when not shown.
  @async
  bool removeFolder(int id, bool fromLibrary);

  @async
  List<LibraryOnlyFolderMessage> notShownFolders();

  @async
  ShowFolderMessage showFolder(String key);

  /// Trimmed, 1 to 100 characters; applies on every device.
  @async
  RenameFolderMessage renameFolder(int id, String name);

  /// [path] "" for the library folder itself; empty when none is known.
  @async
  List<SubfolderMessage> subfolders(int folderId, String path);

  /// Showing applies everywhere; hiding applies here, or with [everywhere] on every device
  /// (a [SubfolderMessage.byId] folder). [path] must be one [subfolders] gave.
  @async
  ShowSubfolderMessage showSubfolder(int folderId, String path, bool shown, bool everywhere);

  /// [onMobileData]: the user allowed mobile data for this run only (`SettingsApi.mobileConsentNeeded`).
  @async
  CauseMessage? indexNow(bool onMobileData);

  /// [hide] hides the files the walk didn't find.
  @async
  int resolveHeldSweep(int folderId, bool hide);
}
