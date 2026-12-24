// SPDX-License-Identifier: GPL-3.0-or-later
import 'outcome.dart';

sealed class SignIn {
  const SignIn();
}

final class SignedIn extends SignIn {
  const SignedIn(this.email);
  final String email;
}

final class SignInCancelled extends SignIn {
  const SignInCancelled();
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

/// A Google account folders read through. [label] is the user's own name for it on this phone. Signed out, its
/// folders stay and wait for it.
typedef DriveAccount = ({String email, String? label, bool signedIn});

enum Encryption { plain, crypt }

enum ClientImport { imported, notDesktop, unreadable, cancelled }

/// What browsing passes through that is no folder, so can't be added.
enum DrivePlace { start, myDrive, sharedDrives, sharedWithMe }

/// [name] is empty for a [place], which has words of its own.
typedef PickableFolder = ({String id, String name, DrivePlace? place});

sealed class Browse {
  const Browse();
}

/// Where browsing starts, [name] is empty when the engine doesn't know it (My Drive).
final class BrowseAt extends Browse {
  const BrowseAt(this.id, this.name, this.folders, {this.place});
  final String id;
  final String name;
  final List<PickableFolder> folders;
  final DrivePlace? place;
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

/// One crypt remote of an rclone.conf, kept under [key]. [wraps] is the remote and path it keeps its files in.
typedef CryptRemote = ({String key, String name, String wraps});

/// Every crypt remote in the file, at least one.
final class CryptImported extends CryptImport {
  const CryptImported(this.remotes);
  final List<CryptRemote> remotes;
}

enum CryptProblem { fileUnreadable, encryptedConfig, noCryptRemote, noPassword, unknownNameMode, unsupportedEncoding }

/// [encoding] is the name encoding for [CryptProblem.unsupportedEncoding], else empty.
final class CryptUnusable extends CryptImport {
  const CryptUnusable(this.problem, {this.encoding = ''});
  final CryptProblem problem;
  final String encoding;
}

final class CryptImportCancelled extends CryptImport {
  const CryptImportCancelled();
}

sealed class ReplaceCrypt {
  const ReplaceCrypt();
}

final class CryptReplaced extends ReplaceCrypt {
  const CryptReplaced();
}

/// The folder keeps the config it had.
final class CryptDoesNotOpen extends ReplaceCrypt {
  const CryptDoesNotOpen();
}

final class CryptCantCheck extends ReplaceCrypt {
  const CryptCantCheck(this.cause);
  final Cause cause;
}

/// Adding lists the folder once, so an unreadable folder is never added.
sealed class AddFolderResult {
  const AddFolderResult();
}

final class FolderAdded extends AddFolderResult {
  const FolderAdded();
}

final class FolderAlreadyAdded extends AddFolderResult {
  const FolderAlreadyAdded();
}

/// In the library through another account or config, and not shown here.
final class FolderInLibrary extends AddFolderResult {
  const FolderInLibrary();
}

/// Its files would be listed twice, so nothing was added.
final class FolderOverlaps extends AddFolderResult {
  const FolderOverlaps({required this.inside});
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
  const ScanListing({this.waitingFor});
  final Cause? waitingFor;
}

final class ScanComplete extends ScanState {
  const ScanComplete(this.at);
  final DateTime at;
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

/// [invalidName] when the trimmed name isn't 1 to 100 characters.
enum RenameFolderResult { renamed, notFound, invalidName }

/// The item whose picture stands for a folder; [thumbnailPath] is null for the phone's, which Android draws.
typedef FolderCover = ({String itemId, String? thumbnailPath});

/// [id] is the engine's source ID, not Drive's. [photos] and [videos] leave out subfolders
/// hidden on this phone.
/// [onPhone]: the phone's own photos, whose [name] is not for showing. [account] is the email it reads through;
/// null for the phone's, and until an account takes a folder from before accounts were kept. [crypt] is the config
/// that opens an encrypted folder; null while this phone has none that does.
typedef LibraryFolder = ({
  int id,
  String name,
  Encryption encryption,
  bool onPhone,
  int photos,
  int videos,
  int awaitingDetails,
  ScanState scan,

  /// Someone else's, shared with [account].
  bool shared,
  String? account,
  CryptRemote? crypt,
});

/// Hiding takes only the files directly in it out of the library; nothing is deleted and the
/// folders inside keep their own choice. [byId]: a walk found its Drive ID, so it can be hidden everywhere.
typedef Subfolder = ({String name, String path, bool shown, bool everywhere, bool byId, FolderCover? cover});

enum ShowSubfolderResult { done, notFound, noSuchSubfolder }

typedef LibraryOnlyFolder = ({String key, String name});

enum ShowFolderResult { shown, notFound, needsConfig, configDoesNotFit }

/// [partial]: only the photos the user picked. [settings]: Android no longer asks, so only its settings can grant it.
enum PhoneAccess { full, partial, ask, settings }
