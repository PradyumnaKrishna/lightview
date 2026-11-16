// SPDX-License-Identifier: GPL-3.0-or-later
import 'outcome.dart';

enum BackupLevel { data, details, complete }

/// A backup's progress, ending in [BackupSaved], [BackupNeedsPassphrase] or [BackupFailed].
sealed class BackupEvent {
  const BackupEvent();
}

/// [done] of [total] files' data written.
final class BackupWriting extends BackupEvent {
  const BackupWriting(this.done, this.total);
  final int done;
  final int total;
}

final class BackupSaved extends BackupEvent {
  const BackupSaved(this.path);
  final String path;
}

final class BackupNeedsPassphrase extends BackupEvent {
  const BackupNeedsPassphrase();
}

final class BackupFailed extends BackupEvent {
  const BackupFailed(this.cause);
  final Cause cause;
}

/// Opened read-only.
typedef PickedFile = ({String uri, String name});

/// What a picked restore file is, read before anything changes.
sealed class RestoreFile {
  const RestoreFile();
}

/// A backup this app can restore: [made] by [device] running Light View [appVersion],
/// [bytes] uncompressed, of the library [folders] (by name); it holds [choices] choice
/// operations and the kept data of [contents] files.
final class BackupFile extends RestoreFile {
  const BackupFile({
    required this.made,
    required this.bytes,
    required this.level,
    required this.device,
    required this.appVersion,
    required this.folders,
    required this.choices,
    required this.contents,
  });
  final DateTime made;
  final int bytes;
  final BackupLevel level;
  final String device;
  final String appVersion;
  final List<String> folders;
  final int choices;
  final int contents;
}

final class LockedFile extends RestoreFile {
  const LockedFile({required this.wrong});
  final bool wrong;
}

/// Why a file can't be restored: not a Light View backup, made by a newer Light View or by
/// an early one, damaged, or with a part missing (its choices).
enum BackupRefusal { notABackup, madeByNewer, madeBefore050, damaged, incomplete }

/// Not a backup this app restores, for [refusal]. Nothing changes.
final class RefusedFile extends RestoreFile {
  const RefusedFile(this.refusal);
  final BackupRefusal refusal;
}

/// The file couldn't be read, for [cause]. Nothing changes.
final class UnreadableFile extends RestoreFile {
  const UnreadableFile(this.cause);
  final Cause cause;
}

/// What restoring a file did: merged it ([Restored]), or refused it, changing nothing, as
/// [RestoreRefused.file] says (it changed since it was inspected, or a part is missing).
sealed class Restore {
  const Restore();
}

final class Restored extends Restore {
  const Restored(this.report);
  final RestoreReport report;
}

final class RestoreRefused extends Restore {
  const RestoreRefused(this.file);
  final RestoreFile file;
}

/// [waiting] fingerprints attach as indexing finds them; [skipped] damaged entries were left out.
typedef RestoreReport = ({int marks, int albums, int inLibrary, int waiting, int contents, int skipped});

/// What reading the recovery key found.
sealed class PassphraseRead {
  const PassphraseRead();
}

final class PassphraseShown extends PassphraseRead {
  const PassphraseShown(this.text);
  final String text;
}

/// The screen lock didn't pass in the last two minutes: ask again, then read again.
final class PassphraseLocked extends PassphraseRead {
  const PassphraseLocked();
}

/// This device doesn't know it (set before keys were kept, or lost with the screen lock).
final class PassphraseUnknown extends PassphraseRead {
  const PassphraseUnknown();
}
