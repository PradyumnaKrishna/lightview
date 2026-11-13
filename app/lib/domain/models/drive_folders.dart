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

final class SignInFailed extends SignIn {
  const SignInFailed(this.cause);
  final Cause cause;
}

enum Encryption { plain, crypt }

typedef PickableFolder = ({String id, String name});

sealed class Browse {
  const Browse();
}

/// Folder [id], named [name] as Drive shows it (crypt names decrypted), holds
/// [folders]: add it, or open one of them.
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

/// What importing `rclone.conf` gave: the crypt remote kept, or why the file can't be
/// used, worded by the engine (no crypt remote, not a Drive remote, a wrong password).
sealed class CryptImport {
  const CryptImport();
}

final class CryptImported extends CryptImport {
  const CryptImported(this.remote);
  final String remote;
}

final class CryptUnusable extends CryptImport {
  const CryptUnusable(this.reason);
  final String reason;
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

/// [id] is the engine's source ID, not Drive's. [photos] and [videos] leave out subfolders
/// hidden on this phone.
typedef LibraryFolder = ({
  int id,
  String name,
  Encryption encryption,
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
});

/// A folder of the library another device added that this phone doesn't show, by its
/// [key] in the library: Show on this phone reads it here too.
typedef LibraryOnlyFolder = ({String key, String name, Encryption encryption});

enum ShowFolderResult { shown, notFound, needsConfig, configDoesNotFit }
