// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../ui/format.dart';

/// Backup and restore's wording.
abstract final class BackupStrings {
  static const title = 'Backup and restore';
  static const savedTo = 'Saved to';
  static const backUp = 'Back up now';
  static const restore = 'Restore';
  static const restoreDetail = 'From Light View or the previous app';
  static const note =
      'Photos are never copied, and backups stay on this phone until you move them. '
      'The files list hidden items. Sign-in and the crypt config aren\'t included.';
  static const authBackUp = 'Back up your library';
  static const authRestore = 'Restore a backup';
  static const backingUp = 'Backing up…';
  static const restoring = 'Restoring…';
  static const restoringStart = 'Reading the backup';

  static String restoringProgress(int read, int total) =>
      total > 0 ? '${formatBytes(read)} of ${formatBytes(total)} read' : '${formatBytes(read)} read';
  static const cancel = 'Cancel';
  static const ok = 'OK';
  static const replace = 'Replace';
  static const restart = 'Restart';
  static const restoreTitle = 'Replace this phone\'s library?';
  static const otherFolders = 'This backup is of other library folders:';
  static const unknownFolders = 'This backup doesn\'t say which library folders it holds; it replaces this phone\'s.';
  static const staged = 'Restart to finish';
  static const stagedMessage = 'Light View restarts to load the restored library.';
  static const unusable = 'This isn\'t a Light View backup or choices file.';
  static const damaged = 'This backup is damaged and can\'t be read; nothing changed.';
  static const imported = 'Choices imported';

  static String unexpected(String detail) => 'Something went wrong; nothing changed.\n\n$detail';
  static const passphrase = 'Passphrase';
  static const passphraseTitle = 'Your backup passphrase';
  static const passphraseMessage =
      'Backups and choices exports are encrypted with this passphrase. Write it down and keep it safe: '
      'restoring after a reinstall or on another phone needs it, and nobody can recover it for you.';
  static const notNow = 'Not now';
  static const copy = 'Copy';
  static const copied = 'Copied; cleared from the clipboard in a minute';
  static const wroteItDown = 'I wrote it down';
  static const typeItBack = 'Type the passphrase';
  static const enterPassphrase = 'This file was made by another install of Light View. Enter its passphrase.';
  static const wrongPassphrase = 'That passphrase doesn\'t open this file. Try again.';
  static const open = 'Open';
  static const done = 'Done';

  static String kind(BackupKind k) => switch (k) {
    BackupKind.library => 'Library',
    BackupKind.libraryAndPreviews => 'Library and previews',
    BackupKind.choices => 'Choices only',
  };

  static String kindDetail(BackupKind k, int bytes) => switch (k) {
    BackupKind.library => 'Catalog, photo details, your choices and thumbnails · ${formatBytes(bytes)}',
    BackupKind.libraryAndPreviews => 'Also the previews, so none download again · ${formatBytes(bytes)}',
    BackupKind.choices => 'Favorites, archive, hidden and albums · ${formatBytes(bytes)}',
  };

  static String progress(BackupCopying p) => '${formatBytes(p.copied)} of ${formatBytes(p.total)}';
  static const close = 'Close';
  static const backupFailed = 'Backup failed';

  static String failed(Cause cause) => switch (cause) {
    Cause.noSpace => 'The phone is out of space; nothing was saved.',
    Cause.noPermission => 'Light View can\'t write to Downloads; nothing was saved.',
    Cause.unreadable => 'The file couldn\'t be read; nothing changed.',
    Cause.offline || Cause.signedOut || Cause.unknown => 'Something went wrong; nothing changed.',
  };
  static String saved(String path) => 'Saved to $path';

  static String full(FullBackup b) {
    final previews = b.withPreviews ? 'with previews' : 'without previews; they download again within the daily limit';
    final from = b.fromPreviousApp ? ' (from the previous app)' : '';
    return 'Made ${formatDay(b.made)}$from · ${formatBytes(b.bytes)} · $previews. The app restarts afterwards.';
  }

  static String report(ChoicesReport r) =>
      'Imported ${r.marks} marks and ${r.albums} albums. ${r.inLibrary} are in the library; '
      '${r.waiting} will attach as indexing finds them.'
      '${r.skipped > 0 ? ' ${r.skipped} damaged entries skipped.' : ''}';
}
