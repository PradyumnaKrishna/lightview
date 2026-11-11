// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../ui/format.dart';

/// Sign-in, Add a folder, Cloud folders and a cloud folder's wording shared by several places, and text computed from values.
abstract final class FoldersStrings {
  static const signIn = 'Sign in';
  static const signInTitle = 'Sign in to Google Drive to see your photos';
  static const signInMessage = 'Light View only reads your photos in Drive; it never changes your files.';
  static const addFolder = 'Add a folder';
  static const importConfig = 'Import rclone.conf';
  static const pasteLink = 'Paste a folder link';
  static const open = 'Open';

  static String otherAccount(String expected) =>
      'Your library\'s folders are in $expected. Sign in with that account, or remove the folders first.';

  static String overlaps({required bool inside}) => inside
      ? 'This folder is inside a folder already in your library, so its photos are there already.'
      : 'This folder holds a folder already in your library. Remove that one first, then add this one.';
  static const cantAdd = 'Can\'t add this folder';
  static const signOut = 'Sign out';

  static String cause(Cause c) => switch (c) {
    Cause.offline => 'Can\'t reach Drive. Try again when online.',
    Cause.signedOut => 'Sign in to Drive first.',
    Cause.noPermission => 'Light View has no access to this folder.',
    Cause.unreadable => 'The folder can\'t be read with these keys.',
    Cause.noSpace || Cause.unknown => 'Something went wrong; nothing was added.',
  };

  static const encrypted = 'Encrypted';

  /// "1,204 photos · 87 videos".
  static String counts(int photos, int videos) => '${_count(photos, 'photo')} · ${_count(videos, 'video')}';

  static String _count(int n, String noun) => '${formatCount(n)} $noun${n == 1 ? '' : 's'}';

  /// How reading the folder goes on this phone.
  static String state(ScanState s) => switch (s) {
    ScanListing(waitingFor: Cause.offline) => 'Waiting for a connection',
    ScanListing(waitingFor: Cause.signedOut) => 'Sign in to Drive to read it',
    ScanListing(waitingFor: _?) => 'Can\'t open it in Drive. Reconnect it.',
    ScanListing(:final found) => 'Reading… ${formatCount(found)} files so far',
    ScanComplete() => 'Up to date',
    ScanIncomplete(:final at) => 'Partly read ${formatWhen(at)}; nothing was marked missing',
    ScanFailed(cause: final c) => cause(c),
  };

  static String tile(int folders, int files) => '${_count(folders, 'folder')} · ${FoldersStrings.files(files)}';

  /// "1 file", "1,204 files".
  static String files(int n) => _count(n, 'file');

  static String reconnectTitle(String name) => 'Reconnect $name';
}
