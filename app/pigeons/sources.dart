// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: Drive sign-in and the library's folders. Regenerate: dart run pigeon --input pigeons/sources.dart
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

/// Not usable: [reason], in the engine's words.
class CryptUnusableMessage extends CryptImportMessage {
  CryptUnusableMessage({required this.reason});
  String reason;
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
    required this.hasChildren,
    required this.shown,
    required this.hiddenBelow,
  });
  String name;
  String path;

  /// Counted as the timeline counts them.
  int photos;
  int videos;

  /// Whether folders inside it are known: [SourcesApi.subfolders] lists them.
  bool hasChildren;

  /// False when hidden on this phone: the files directly in it are out of the library
  /// and read no further. The folders inside keep their own choice.
  bool shown;

  /// Whether a folder anywhere inside it is hidden.
  bool hiddenBelow;
}

/// What renaming a library folder did.
enum RenameFolderMessage {
  renamed,
  notFound,

  /// The name is empty or longer than 100 characters once trimmed; nothing changed.
  invalidName,
}

/// What showing or hiding a subfolder did.
enum ShowSubfolderMessage {
  done,

  /// No such library folder.
  notFound,

  /// The path isn't one [SourcesApi.subfolders] lists; nothing changed.
  noSuchSubfolder,
}

@HostApi()
abstract class SourcesApi {
  /// The signed-in account's email ("" when unknown), or null when signed out.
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

  /// False when no such folder was in the library.
  @async
  bool removeFolder(int id);

  /// Names library folder [id] [name] (trimmed, 1 to 100 characters) on this phone only.
  @async
  RenameFolderMessage renameFolder(int id, String name);

  /// [path] "" for the library folder itself; empty when none is known.
  @async
  List<SubfolderMessage> subfolders(int folderId, String path);

  /// Shows the files directly in folder [path] of library folder [folderId] on this
  /// phone, or hides them; [path] is one [subfolders] gave.
  @async
  ShowSubfolderMessage showSubfolder(int folderId, String path, bool shown);

  /// Walks every library folder again now; a failed start says why.
  @async
  CauseMessage? indexNow();

  /// [hide] hides the files the walk didn't find.
  @async
  int resolveHeldSweep(int folderId, bool hide);
}
