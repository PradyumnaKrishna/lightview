// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/outcome.dart';
import '../../ui/format.dart';

/// Sign-in, Add a folder, Cloud folders and a cloud folder's wording shared by several places, and text computed from values.
abstract final class FoldersStrings {
  static const signIn = 'Sign in';
  static const signInTitle = 'Sign in to Google Drive to see your photos';
  static const signInMessage = 'Light View only reads your photos in Drive; it never changes your files.';
  static const addFolder = 'Add a folder';

  static String otherAccount(String expected) =>
      'Your library\'s folders are in $expected. Sign in with that account, or remove the folders first.';

  static String overlaps({required bool inside}) => inside
      ? 'This folder is inside a folder already in your library, so its photos are there already.'
      : 'This folder holds a folder already in your library. Remove that one first, then add this one.';

  static String cause(Cause c) => switch (c) {
    Cause.offline => 'Can\'t reach Drive. Try again when online.',
    Cause.signedOut => 'Sign in to Drive first.',
    Cause.noPermission => 'Light View has no access to this folder.',
    Cause.unreadable => 'The folder can\'t be read with these keys.',
    Cause.noSpace || Cause.unknown => 'Something went wrong; nothing was added.',
  };

  /// The rclone crypt config's row, on Cloud folders and an encrypted folder's page.
  static const cryptConfig = 'rclone crypt config';
  static const noCrypt = 'None loaded';

  /// "1,204 photos · 87 videos".
  /// "12 photos · 3 folders": what a folder holds directly, leaving out what it has none of.
  static String contents({required int photos, required int videos, required int folders}) => [
    if (photos > 0) _count(photos, 'photo'),
    if (videos > 0) _count(videos, 'video'),
    if (folders > 0) _count(folders, 'folder'),
  ].join(' · ');

  static String _count(int n, String noun) => '${formatCount(n)} $noun${n == 1 ? '' : 's'}';

  /// "3 gone from Drive": a library folder's files complete checks no longer find.
  static String gone(int n) => '${formatCount(n)} gone from Drive';

  static String tile(int folders, int files) => '${_count(folders, 'folder')} · ${FoldersStrings.files(files)}';

  /// "1 file", "1,204 files".
  static String files(int n) => _count(n, 'file');

  static String reconnectTitle(String name) => 'Reconnect $name';
}
