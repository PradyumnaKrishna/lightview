// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../ui/format.dart';

/// Backup and restore's wording shared by several places, and text computed from values.
abstract final class BackupStrings {
  static const restore = 'Restore';
  static const restoring = 'Restoring…';

  static String restoringProgress(int read, int total) =>
      total > 0 ? '${formatBytes(read)} of ${formatBytes(total)} read' : '${formatBytes(read)} read';
  static const damaged = 'This backup is damaged and can\'t be read; nothing changed.';

  static String unexpected(String detail) => 'Something went wrong; nothing changed.\n\n$detail';
  static const passphrase = 'Passphrase';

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
