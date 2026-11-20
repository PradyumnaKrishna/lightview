// SPDX-License-Identifier: GPL-3.0-or-later
/// Sign-in's and folders' wording shared by several pages.
library;

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../ui/format.dart';

const signInTitle = 'Sign in to Google Drive to see your photos';

const signInMessage = 'Light View only reads your photos in Drive; it never changes your files.';

String folderCauseText(Cause c) => switch (c) {
  Cause.offline => 'Can\'t reach Drive. Try again when online.',
  Cause.signedOut => 'Sign in to Drive first.',
  Cause.noPermission => 'Light View has no access to this folder.',
  Cause.unreadable => 'The folder can\'t be read with these keys.',
  Cause.noSpace || Cause.unknown => 'Something went wrong; nothing was added.',
};

/// Why an imported `rclone.conf` wasn't kept, shown where it was imported.
String cryptUnusableText(CryptUnusable u) => switch (u.problem) {
  CryptProblem.fileUnreadable => 'This file can\'t be read.',
  CryptProblem.encryptedConfig => 'This config is encrypted: export a plain copy with `rclone config show`.',
  CryptProblem.noSuchRemote => 'No crypt remote named "${u.subject}".',
  CryptProblem.noCryptRemote => 'No crypt remote in this config.',
  CryptProblem.severalRemotes => 'Several crypt remotes: choose one.',
  CryptProblem.noPassword => 'The remote has no password.',
  CryptProblem.unknownNameMode => 'Light View doesn\'t know this config\'s filename_encryption.',
  CryptProblem.unsupportedEncoding => 'Light View reads base32 and base64 names, not ${u.subject}.',
  CryptProblem.cantCheck => switch (u.cause) {
    Cause.offline => 'Couldn\'t check this config against ${u.subject}. Try again when online.',
    Cause.signedOut => 'Couldn\'t check this config against ${u.subject}. Sign in to Drive first.',
    _ => 'Couldn\'t check this config against ${u.subject}. Try again later.',
  },
  CryptProblem.doesNotOpenFolder =>
    'This config doesn\'t open the files in ${u.subject}: '
        'its passwords or name settings are not the ones they were encrypted with.',
  CryptProblem.doesNotOpenLibrary =>
    'This config doesn\'t open your library\'s encrypted folders: '
        'its passwords or name settings are not the ones they were encrypted with.',
};

/// "12 photos · 3 folders": what a folder holds directly, leaving out what it has none of.
String folderContentsText({required int photos, required int videos, required int folders}) => [
  if (photos > 0) countOf(photos, 'photo'),
  if (videos > 0) countOf(videos, 'video'),
  if (folders > 0) countOf(folders, 'folder'),
].join(' · ');

/// "1 file", "1,204 files".
String countOf(int n, String noun) => '${formatCount(n)} $noun${n == 1 ? '' : 's'}';
