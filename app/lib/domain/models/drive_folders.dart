// SPDX-License-Identifier: GPL-3.0-or-later
import 'outcome.dart';

sealed class SignIn {
  const SignIn();
}

/// [email] is "" when Drive didn't say.
final class SignedIn extends SignIn {
  const SignedIn(this.email);
  final String email;
}

final class SignInCancelled extends SignIn {
  const SignInCancelled();
}

final class SignInOtherAccount extends SignIn {
  const SignInOtherAccount(this.expected);
  final String expected;
}

/// No Google client is set up yet.
final class SignInNoClient extends SignIn {
  const SignInNoClient();
}

/// Google refused the user's client: deleted, disabled or mistyped in their project.
final class SignInClientRefused extends SignIn {
  const SignInClientRefused();
}

final class SignInFailed extends SignIn {
  const SignInFailed(this.cause);
  final Cause cause;
}

enum Encryption { plain, crypt }

enum ClientImport { imported, notDesktop, unreadable, cancelled }

typedef PickableFolder = ({String id, String name});

sealed class Browse {
  const Browse();
}

/// Where browsing starts, [name] is empty when the engine doesn't know it (My Drive, a pasted link's folder).
final class BrowseAt extends Browse {
  const BrowseAt(this.id, this.name, this.folders);
  final String id;
  final String name;
  final List<PickableFolder> folders;
}

final class BrowseNotFound extends Browse {
  const BrowseNotFound();
}

final class BrowseNoConfig extends Browse {
  const BrowseNoConfig();
}

final class BrowseFailed extends Browse {
  const BrowseFailed(this.cause);
  final Cause cause;
}

sealed class CryptImport {
  const CryptImport();
}

final class CryptImported extends CryptImport {
  const CryptImported(this.remote);
  final String remote;
}

enum CryptProblem {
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

/// [subject] is what [problem] names (the remote, the name encoding or the library folder), else empty.
final class CryptUnusable extends CryptImport {
  const CryptUnusable(this.problem, {this.subject = '', this.cause = Cause.unknown});
  final CryptProblem problem;
  final String subject;
  final Cause cause;
}

final class CryptImportCancelled extends CryptImport {
  const CryptImportCancelled();
}

/// Adding lists the folder once, so an unreadable folder is never added.
sealed class AddFolderResult {
  const AddFolderResult();
}

final class FolderAdded extends AddFolderResult {
  const FolderAdded(this.sourceId);
  final int sourceId;
}

final class FolderAlreadyAdded extends AddFolderResult {
  const FolderAlreadyAdded(this.sourceId);
  final int sourceId;
}

/// Its files would be listed twice, so nothing was added.
final class FolderOverlaps extends AddFolderResult {
  const FolderOverlaps(this.sourceId, {required this.inside});
  final int sourceId;
  final bool inside;
}

final class FolderUnreadable extends AddFolderResult {
  const FolderUnreadable(this.cause);
  final Cause cause;
}

sealed class ScanState {
  const ScanState();
}

/// [waitingFor] is set only when the folder itself stopped answering.
final class ScanListing extends ScanState {
  const ScanListing(this.found, {this.waitingFor});
  final int found;
  final Cause? waitingFor;
}

final class ScanComplete extends ScanState {
  const ScanComplete(this.at, {required this.added, required this.changed, required this.missing});
  final DateTime at;
  final int added;
  final int changed;
  final int missing;
}

/// Partly listed: nothing was marked missing.
final class ScanIncomplete extends ScanState {
  const ScanIncomplete(this.at);
  final DateTime at;
}

final class ScanFailed extends ScanState {
  const ScanFailed(this.cause);
  final Cause cause;
}

enum RemoveFolderResult { removed, notFound }

/// [invalidName] when the trimmed name isn't 1 to 100 characters.
enum RenameFolderResult { renamed, notFound, invalidName }

/// [id] is the engine's source ID, not Drive's. [photos] and [videos] leave out subfolders
/// hidden on this phone.
/// [onPhone]: the phone's own photos, whose [name] is not for showing.
typedef LibraryFolder = ({
  int id,
  String name,
  Encryption encryption,
  bool onPhone,
  int photos,
  int videos,
  int missing,
  int unreadable,
  int awaitingDetails,
  ScanState scan,
});

/// Hiding takes only the files directly in it out of the library; nothing is deleted and the
/// folders inside keep their own choice. [byId]: a walk found its Drive ID, so it can be hidden everywhere.
typedef Subfolder = ({
  String name,
  String path,
  int photos,
  int videos,
  int folders,
  bool shown,
  bool everywhere,
  bool byId,
  bool hiddenBelow,
  String? coverId,
});

enum ShowSubfolderResult { done, notFound, noSuchSubfolder }

typedef LibraryOnlyFolder = ({String key, String name, Encryption encryption});

enum ShowFolderResult { shown, notFound, needsConfig, configDoesNotFit }

/// [partial]: only the photos the user picked. [settings]: Android no longer asks, so only its settings can grant it.
enum PhoneAccess { full, partial, ask, settings }
