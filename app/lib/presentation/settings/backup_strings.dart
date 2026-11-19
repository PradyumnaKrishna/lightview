// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import '../../domain/models/backup.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../ui/format.dart';

/// Backup and restore's wording shared by several places, and text computed from values.
abstract final class BackupStrings {
  static const restore = 'Restore';

  /// The library folders a backup was made of, listed under its description.
  static String folders(List<String> folders) =>
      ['Of the library folders:', for (final f in folders) '· $f'].join('\n');

  static String restoringProgress(int read, int total) =>
      total > 0 ? '${formatBytes(read)} of ${formatBytes(total)} read' : '${formatBytes(read)} read';

  /// What a backup holds, in a file or in Drive: the same three labels wherever a level shows.
  static String level(BackupLevel l) => switch (l) {
    BackupLevel.data => 'Albums and favorites',
    BackupLevel.details => 'With photo details',
    BackupLevel.complete => 'With details and previews',
  };

  static String levelDetail(BackupLevel l, int bytes) => switch (l) {
    BackupLevel.data => 'Favorites, archive, hidden and albums · ${formatBytes(bytes)}',
    BackupLevel.details => 'Also dates, places and cameras, so no original is read again · ${formatBytes(bytes)}',
    BackupLevel.complete => 'Also previews, so none download again · ${formatBytes(bytes)}',
  };

  static String progress(BackupWriting p) => '${formatCount(p.done)} of ${formatCount(p.total)} files';

  static String failed(Cause cause) => switch (cause) {
    Cause.noSpace => 'The phone is out of space; nothing was saved.',
    Cause.noPermission => 'Light View can\'t write to Downloads; nothing was saved.',
    Cause.unreadable => 'The file couldn\'t be read; nothing changed.',
    Cause.offline || Cause.signedOut || Cause.unknown => 'Something went wrong; nothing changed.',
  };
  static String saved(String path) => 'Saved to $path';

  /// What a backup is, for the user to recognise it before restoring.
  static String describe(BackupFile b) =>
      'Made ${formatDay(b.made)} on ${b.device} · ${level(b.level)} · ${formatBytes(b.bytes)}';

  /// What restoring [l] adds; never a replacement.
  static String merges(BackupLevel l) => switch (l) {
    BackupLevel.data => 'Adds its albums and favorites. Nothing here is replaced.',
    BackupLevel.details => 'Adds its albums, favorites and photo details. Nothing here is replaced.',
    BackupLevel.complete => 'Adds its albums, favorites, photo details and previews. Nothing here is replaced.',
  };

  static String report(RestoreReport r) =>
      'Added ${r.albums} albums and ${r.marks} other changes. ${r.inLibrary} are in the library; '
      '${r.waiting} will attach as indexing finds them.'
      '${r.contents > 0 ? ' Photo details came back for ${formatCount(r.contents)} files.' : ''}'
      '${r.skipped > 0 ? ' ${r.skipped} damaged entries skipped.' : ''}';

  // Backup to Drive. One noun, "backup", for a dated backup in Drive and a backup file;
  // "albums and favorites" for what the user made; "recovery key" after Signal and Ente.
  // The switch's subtitle says that photos aren't uploaded.

  /// Under Update now: paused; the sync stage running in the background ([library]) and what
  /// is left of it; a problem only the user can fix; why sync's work waits; or when it last
  /// finished.
  static String syncState(SyncStatus s, LibraryStatus? library, {required bool paused}) {
    if (paused) return 'Paused';
    if (library?.running case final stage? when stage.isSync) return syncWork(stage, library!.runningLeft);
    if (s.problem case final problem? when problem.needsOwner) {
      return syncProblem(problem, s.problemDevice);
    }
    final waiting = library?.stages.where((st) => st.stage.isSync && st.waiting != null).firstOrNull?.waiting;
    return switch ((waiting, s.problem, s.lastSynced)) {
      (final wait?, _, _) => waits(wait),
      (null, final problem?, _) => syncProblem(problem, s.problemDevice),
      (null, null, final at?) => 'Last backed up ${formatWhen(at)}',
      (null, null, null) => 'Not backed up yet',
    };
  }

  /// A sync [stage]'s work, as the work notification titles it, with what is [left] of it when counted.
  ///
  /// [stage] must be one of sync's ([Stage.isSync]); any other throws an [ArgumentError].
  static String syncWork(Stage stage, int? left) {
    final what = switch (stage) {
      Stage.keys => 'Checking the library\'s keys',
      Stage.choices => 'Updating albums and favorites',
      Stage.fetch => 'Downloading from your backup',
      Stage.upload => 'Backing up to Drive',
      Stage.copy => 'Saving today\'s backup',
      Stage.walk ||
      Stage.details ||
      Stage.local ||
      Stage.previews => throw ArgumentError.value(stage, 'stage', 'not sync\'s'),
    };
    return left != null ? '$what · ${formatCount(left)} left' : what;
  }

  /// What a stage with work waits for.
  static String waits(StageWait w) => switch (w) {
    StageWait.paused => 'Paused',
    StageWait.signedOut => 'Signed out of Google',
    StageWait.storageLow => 'Waiting for storage space',
    StageWait.batteryLow => 'Waiting for the battery to charge',
    StageWait.offline => 'Waiting for a connection',
    StageWait.wifi => 'Waiting for Wi-Fi',
    StageWait.charger => 'Waiting for the charger',
    StageWait.dailyLimit => 'Today\'s data limit reached',
    StageWait.needsPassphrase => 'Needs your recovery key',
  };

  /// The user's words for [p]; [device] names the device it is about, when it is about one.
  static String syncProblem(SyncProblem p, [String? device]) => switch (p) {
    SyncProblem.signedOut => 'Signed out of Google',
    SyncProblem.offline => 'Waiting for a connection',
    SyncProblem.noSpace => 'Google Drive is full',
    SyncProblem.keyChanged => 'Backup was restarted on another device · turn it off and on here',
    SyncProblem.passphraseChanged => 'Recovery key changed on another device',
    SyncProblem.damaged => 'Some backup data couldn\'t be read',
    SyncProblem.needsUpdate => 'Update Light View on ${device ?? 'your other device'} to keep backing up',
    SyncProblem.rollback => '${device ?? 'A device'}\'s backup went back to an older state',
    SyncProblem.libraryDeleted => switch (device) {
      final d? => 'Backup in Drive was deleted from $d. Albums and favorites here stay.',
      null => 'Light View\'s data in Drive was deleted. Albums and favorites here stay.',
    },
    SyncProblem.unknown => 'Couldn\'t back up · will try again',
  };

  /// How often a dated backup is saved to Drive: on its own row and under Backups in Drive.
  static String every(BackupEvery e) => switch (e) {
    BackupEvery.daily => 'Daily',
    BackupEvery.weekly => 'Weekly',
  };

  /// Offered when this device joined with a key whose recovery key it never knew, and in
  /// the recovery key's group while this device can't show the current one.
  static const makeNewKey = 'Make a new recovery key';

  /// Under the recovery key's field when the one entered doesn't open the library's data or a backup file.
  static const wrongPassphrase = 'Incorrect recovery key';

  /// [passphrase] as the user writes it down: in groups of four, or of five for the 30
  /// digits of a passphrase made before letters were used.
  static String grouped(String passphrase) {
    final size = RegExp(r'^\d{30}$').hasMatch(passphrase) ? 5 : 4;
    return [for (var i = 0; i < passphrase.length; i += size) passphrase.substring(i, min(i + size, passphrase.length))]
        .join(' ');
  }
}
