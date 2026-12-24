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

sealed class SignInMessage {}

/// [email] "" when Drive didn't say.
class SignedInMessage extends SignInMessage {
  SignedInMessage({required this.email});
  String email;
}

class SignInCancelledMessage extends SignInMessage {}

class SignInOtherAccountMessage extends SignInMessage {
  SignInOtherAccountMessage({required this.expected});
  String expected;
}

/// No Google client is set up yet: Settings › Google client comes first.
class SignInNoClientMessage extends SignInMessage {}

/// Google refused the user's client: deleted, disabled or mistyped in their project.
class SignInClientRefusedMessage extends SignInMessage {}

class SignInFailedMessage extends SignInMessage {
  SignInFailedMessage({required this.cause});
  CauseMessage cause;
}

enum EncryptionMessage { plain, crypt }

class PickableFolderMessage {
  PickableFolderMessage({required this.id, required this.name});
  String id;
  String name;
}

sealed class BrowseMessage {}

class BrowseAtMessage extends BrowseMessage {
  BrowseAtMessage({required this.id, required this.folders});
  String id;
  List<PickableFolderMessage> folders;
}

class BrowseNotFoundMessage extends BrowseMessage {}

class BrowseNoConfigMessage extends BrowseMessage {}

class BrowseFailedMessage extends BrowseMessage {
  BrowseFailedMessage({required this.cause});
  CauseMessage cause;
}

sealed class CryptImportMessage {}

class CryptImportedMessage extends CryptImportMessage {
  CryptImportedMessage({required this.remote});
  String remote;
}

enum CryptProblemMessage {
  fileUnreadable,
  encryptedConfig,
  noSuchRemote,
  noCryptRemote,
  severalRemotes,
  noPassword,
  unknownNameMode,
  unsupportedEncoding,
  cantCheck,
  doesNotOpenFolder,
  doesNotOpenLibrary,
}

/// [subject] is the remote, the encoding or the library folder's name, by [problem]; [cause] only for
/// [CryptProblemMessage.cantCheck].
class CryptUnusableMessage extends CryptImportMessage {
  CryptUnusableMessage({required this.problem});
  CryptProblemMessage problem;
  String? subject;
  CauseMessage? cause;
}

class CryptImportCancelledMessage extends CryptImportMessage {}

sealed class AddFolderMessage {}

class FolderAddedMessage extends AddFolderMessage {
  FolderAddedMessage({required this.sourceId});
  int sourceId;
}

class FolderAlreadyAddedMessage extends AddFolderMessage {
  FolderAlreadyAddedMessage({required this.sourceId});
  int sourceId;
}

/// [inside] library folder [sourceId], or holds it.
class FolderOverlapsMessage extends AddFolderMessage {
  FolderOverlapsMessage({required this.sourceId, required this.inside});
  int sourceId;
  bool inside;
}

class FolderUnreadableMessage extends AddFolderMessage {
  FolderUnreadableMessage({required this.cause});
  CauseMessage cause;
}

sealed class ScanMessage {}

/// [waitingFor] says why when the folder itself stopped answering, else null.
class ScanListingMessage extends ScanMessage {
  ScanListingMessage({required this.found, this.waitingFor});
  int found;
  CauseMessage? waitingFor;
}

/// [at] in epoch ms.
class ScanCompleteMessage extends ScanMessage {
  ScanCompleteMessage({required this.at, required this.added, required this.changed, required this.missing});
  int at;
  int added;
  int changed;
  int missing;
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

class LibraryFolderMessage {
  LibraryFolderMessage({
    required this.id,
    required this.name,
    required this.encryption,
    required this.onPhone,
    required this.photos,
    required this.videos,
    required this.missing,
    required this.unreadable,
    required this.awaitingDetails,
    required this.scan,
  });

  int id;
  String name;
  EncryptionMessage encryption;

  /// The phone's own photos rather than a cloud folder; its [name] is not for showing.
  bool onPhone;

  /// Present files, outside the subfolders hidden on this phone.
  int photos;
  int videos;
  int missing;
  int unreadable;
  int awaitingDetails;
  ScanMessage scan;
}

class SubfolderMessage {
  SubfolderMessage({
    required this.name,
    required this.path,
    required this.photos,
    required this.videos,
    required this.folders,
    required this.shown,
    required this.everywhere,
    required this.byId,
    required this.hiddenBelow,
  });
  String name;
  String path;

  /// Counted as the timeline counts them.
  int photos;
  int videos;
  int folders;

  /// False when hidden here: its own files leave the library and are read no further. Folders inside keep
  /// their own choice.
  bool shown;

  /// Hidden by Drive folder ID on every device ([shown] is false too).
  bool everywhere;
  bool byId;
  bool hiddenBelow;

  /// The phone's folders only: the item whose thumbnail its tile shows.
  String? coverId;
}

class LibraryOnlyFolderMessage {
  LibraryOnlyFolderMessage({required this.key, required this.name, required this.encryption});
  String key;
  String name;
  EncryptionMessage encryption;
}

/// [partial]: only photos the user picked. [settings]: Android no longer asks, so only its settings can grant it.
enum PhoneAccessMessage { full, partial, ask, settings }

enum ShowFolderMessage { shown, notFound, needsConfig, configDoesNotFit }

enum RenameFolderMessage { renamed, notFound, invalidName }

enum ShowSubfolderMessage { done, notFound, noSuchSubfolder }

@HostApi()
abstract class SourcesApi {
  /// "" when unknown, null when signed out. On a cold start it waits for the engine to open.
  @async
  String? account();

  /// Read-only Drive access; shows Google's consent screen when needed.
  @async
  SignInMessage signIn();

  @async
  void signOut();

  @async
  String? cryptRemote();

  @async
  CryptImportMessage importCrypt();

  @async
  BrowseMessage browseTop(EncryptionMessage encryption);

  @async
  BrowseMessage browse(String id, EncryptionMessage encryption);

  @async
  BrowseMessage browseLink(String link, EncryptionMessage encryption);

  @async
  AddFolderMessage addFolder(String id, String name, EncryptionMessage encryption);

  /// Its photos stay, matched by the walk.
  @async
  AddFolderMessage reconnectFolder(int sourceId, String id, EncryptionMessage encryption);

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
