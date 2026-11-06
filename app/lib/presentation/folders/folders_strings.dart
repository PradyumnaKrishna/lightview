// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../ui/format.dart';

/// Sign-in, Add a folder and Cloud folders' wording.
abstract final class FoldersStrings {
  static const signIn = 'Sign in';
  static const signInTitle = 'Sign in to Google Drive to see your photos';
  static const signInMessage = 'Light View only reads your Drive; it never changes anything there.';
  static const signedOutBanner = 'Signed out of Drive: new photos and originals wait';
  static const addFolder = 'Add a folder';
  static const noPhotos = 'No photos yet';
  static const noPhotosMessage = 'Choose the Drive folder that holds your photos.';
  static const plain = 'A Drive folder';
  static const crypt = 'Encrypted (rclone)';
  static const pickInside = 'Open the folder that holds your photos, then add it.';
  static const importConfig = 'Import rclone.conf';
  static const importConfigMessage = 'Light View keeps only its crypt section, to read your encrypted folder.';
  static const pasteLink = 'Paste a folder link';
  static const notFound = 'The encrypted folder isn\'t where the config says. Paste its Drive link instead.';
  static const link = 'Drive folder link';
  static const open = 'Open';
  static const addThis = 'Add this folder';
  static const useWholeRemote = 'Use whole remote';
  static const noFolders = 'No folders inside';
  static const added = 'Added. Finding your photos…';
  static const alreadyAdded = 'That folder is already in your library';

  static const otherAccountTitle = 'Another account';
  static String otherAccount(String expected) =>
      'Your library\'s folders are in $expected. Sign in with that account, or remove the folders first.';

  static String overlaps({required bool inside}) => inside
      ? 'This folder is inside a folder already in your library, so its photos are there already.'
      : 'This folder holds a folder already in your library. Remove that one first, then add this one.';
  static const cantAdd = 'Can\'t add this folder';
  static const myDrive = 'My Drive';
  static const title = 'Cloud folders';
  static const indexNow = 'Index now';
  static const remove = 'Remove';
  static const removeFolder = 'Remove folder';
  static const removeTitle = 'Remove this folder?';
  static const removeMessage =
      'Its photos leave this phone\'s library. Nothing in your Drive changes. '
      'Favorites and albums come back if you add it again.';
  static const account = 'Account';
  static const signOut = 'Sign out';
  static const signOutTitle = 'Sign out of Drive?';
  static const signOutMessage = 'Your library stays on this phone. New photos and originals wait until you sign in.';
  static const cryptConfig = 'Encryption keys';
  static const update = 'Update';
  static const none = 'None';

  static String cause(Cause c) => switch (c) {
    Cause.offline => 'Can\'t reach Drive. Try again when online.',
    Cause.signedOut => 'Sign in to Drive first.',
    Cause.noPermission => 'Light View has no access to this folder.',
    Cause.unreadable => 'The folder can\'t be read with these keys.',
    Cause.noSpace || Cause.unknown => 'Something went wrong; nothing was added.',
  };

  static String counts(LibraryFolder f) {
    final parts = [
      '${formatCount(f.files)} files',
      // The word Library health uses for a held sweep's files.
      if (f.missing > 0) '${formatCount(f.missing)} not found',
      if (f.awaitingDetails > 0) '${formatCount(f.awaitingDetails)} awaiting details',
    ];
    return '${f.encryption == Encryption.crypt ? 'Encrypted · ' : ''}${parts.join(' · ')}';
  }

  static String scan(ScanState s) => switch (s) {
    ScanListing(waitingForCloud: true) => 'Listing paused: the cloud can\'t be reached',
    ScanListing(:final found) => 'Listing… ${formatCount(found)} files so far',
    ScanComplete(:final at, :final added, :final changed, :final missing) => [
      'Indexed ${formatWhen(at)}',
      if (added > 0) '$added new',
      if (changed > 0) '$changed changed',
      if (missing > 0) '$missing not found',
    ].join(' · '),
    ScanIncomplete(:final at) => 'Partly indexed ${formatWhen(at)}; nothing was marked missing',
    ScanFailed(cause: final c) => cause(c),
  };

  static String tile(int folders, int files) =>
      '$folders folder${folders == 1 ? '' : 's'} · ${formatCount(files)} files';
}
